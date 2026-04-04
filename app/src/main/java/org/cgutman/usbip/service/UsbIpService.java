package org.cgutman.usbip.service;

import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.cgutman.usbip.config.UsbIpConfig;
import org.cgutman.usbip.server.UsbDeviceInfo;
import org.cgutman.usbip.server.UsbIpServer;
import org.cgutman.usbip.server.UsbRequestHandler;
import org.cgutman.usbip.server.protocol.ProtoDefs;
import org.cgutman.usbip.server.protocol.UsbIpDevice;
import org.cgutman.usbip.server.protocol.UsbIpInterface;
import org.cgutman.usbip.server.protocol.dev.UsbIpDevicePacket;
import org.cgutman.usbip.server.protocol.dev.UsbIpSubmitUrb;
import org.cgutman.usbip.server.protocol.dev.UsbIpSubmitUrbReply;
import org.cgutman.usbip.server.protocol.dev.UsbIpUnlinkUrb;
import org.cgutman.usbip.server.protocol.dev.UsbIpUnlinkUrbReply;
import org.cgutman.usbip.usb.GenericDeviceConnection;
import org.cgutman.usbip.usb.UsbControlHelper;
import org.cgutman.usbip.usb.XferUtils;
import org.cgutman.usbipserverforandroid.generic.R;

import android.graphics.RectF;
import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiManager.WifiLock;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.PowerManager.WakeLock;
import android.util.SparseArray;

import androidx.annotation.RequiresApi;
import androidx.core.app.NotificationCompat;

public class UsbIpService extends Service implements UsbRequestHandler {
    private BroadcastReceiver broadcastReceiver;
    private boolean broadcastReceiverRegistered = false;
    private SparseArray<AttachedDeviceContext> connections;
    private HashMap<Socket, AttachedDeviceContext> socketMap;
    private UsbDeviceInfo deviceInfo;
    private UsbIpServer server;
    private WakeLock cpuWakeLock;
    private WifiLock highPerfWifiLock;
    private WifiLock lowLatencyWifiLock;

    public static volatile GenericDeviceConnection activeDevice = null;

    // Set by UsbIpConfig before first connection
    public static volatile int   screenWidth  = 1200;
    public static volatile int   screenHeight = 2000;
    public static volatile float screenXdpi   = 224f;
    public static volatile float screenYdpi   = 224f;
    public static volatile RectF activeRegion  = null;
    public static volatile int   barrelMapping = 0; // 0=right click, 1=middle click

    private static final boolean DEBUG = false;
    private static final int NOTIFICATION_ID = 100;
    private static final String CHANNEL_ID = "serviceInfo";

    private void updateNotification() {
        Intent intent = new Intent(this, UsbIpConfig.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        int intentFlags = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            intentFlags |= PendingIntent.FLAG_IMMUTABLE;
        }

        PendingIntent pendIntent = PendingIntent.getActivity(this, 0, intent, intentFlags);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(getApplicationContext(), CHANNEL_ID)
                .setSmallIcon(R.drawable.notification_icon)
                .setOngoing(true)
                .setSilent(true)
                .setTicker("Tablet Server Running")
                .setContentTitle("Tablet Server Running")
                .setAutoCancel(false)
                .setContentIntent(pendIntent)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE);

        deviceInfo = constructTabletDeviceInfo();

        GenericDeviceConnection dev = activeDevice;
        if (dev != null) {
            builder.setContentText(String.format("Connected %dx%d", dev.logicalMaxX + 1, dev.logicalMaxY + 1));
        } else {
            builder.setContentText("Waiting for connection...");
        }

        startForeground(NOTIFICATION_ID, builder.build());
    }

    @RequiresApi(api = Build.VERSION_CODES.TIRAMISU)
    @SuppressLint({"UseSparseArrays", "UnspecifiedRegisterReceiverFlag"})
    @Override
    public void onCreate() {
        super.onCreate();

        connections = new SparseArray<>();
        socketMap   = new HashMap<>();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        WifiManager  wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);

        cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TabletServerGeneric:Service");
        cpuWakeLock.acquire();

        highPerfWifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "TabletServerGeneric:HP");
        highPerfWifiLock.acquire();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            lowLatencyWifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "TabletServerGeneric:LL");
            lowLatencyWifiLock.acquire();
        }

        server = new UsbIpServer();
        server.start(this);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Service Info", NotificationManager.IMPORTANCE_DEFAULT);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }

        updateNotification();

        broadcastReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!"penOutOfRange".equalsIgnoreCase(intent.getAction())) return;
                GenericDeviceConnection dev = activeDevice;
                if (dev == null) return;
                TabletData data = new TabletData();
                data.penInRange = false;
                dev.pendingData.offer(data);
            }
        };

        IntentFilter filter = new IntentFilter("penOutOfRange");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(broadcastReceiver, filter, RECEIVER_EXPORTED);
        } else {
            registerReceiver(broadcastReceiver, filter);
        }
        broadcastReceiverRegistered = true;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        server.stop();
        if (lowLatencyWifiLock != null) lowLatencyWifiLock.release();
        highPerfWifiLock.release();
        cpuWakeLock.release();
        if (broadcastReceiverRegistered) {
            unregisterReceiver(broadcastReceiver);
            broadcastReceiverRegistered = false;
        }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private static final int FLAG_POSSIBLE_SPEED_FULL = 0x02;

    private UsbDeviceInfo constructTabletDeviceInfo() {
        UsbDeviceInfo info   = new UsbDeviceInfo();
        UsbIpDevice   ipDev  = new UsbIpDevice();

        ipDev.path   = "/sys/devices/pci0000:00/0000:00:01.2/usb1/1-1";
        ipDev.busnum = 1;
        ipDev.devnum = 1;
        ipDev.busid  = "1-1";

        ipDev.idVendor  = 5824;
        ipDev.idProduct = 1501;
        ipDev.bcdDevice = 0;

        ipDev.bDeviceClass    = 0;
        ipDev.bDeviceSubClass = 0;
        ipDev.bDeviceProtocol = 0;

        ipDev.bConfigurationValue = 1;
        ipDev.bNumConfigurations  = 1;
        ipDev.bNumInterfaces      = 1;

        info.dev        = ipDev;
        info.interfaces = new UsbIpInterface[1];
        info.interfaces[0] = new UsbIpInterface();
        info.interfaces[0].bInterfaceClass    = (byte) 0x03; // HID
        info.interfaces[0].bInterfaceSubClass = 0;
        info.interfaces[0].bInterfaceProtocol = 0;

        ipDev.speed = FLAG_POSSIBLE_SPEED_FULL;
        return info;
    }

    @Override
    public List<UsbDeviceInfo> getDevices() {
        List<UsbDeviceInfo> devices = new ArrayList<>();
        devices.add(deviceInfo);
        return devices;
    }

    private static void sendReply(Socket s, UsbIpSubmitUrbReply reply, int status) {
        reply.status = status;
        try {
            synchronized (s) { s.getOutputStream().write(reply.serialize()); }
        } catch (IOException e) { e.printStackTrace(); }
    }

    private static void sendReply(Socket s, UsbIpUnlinkUrbReply reply, int status) {
        reply.status = status;
        try {
            synchronized (s) { s.getOutputStream().write(reply.serialize()); }
        } catch (IOException e) { e.printStackTrace(); }
    }

    private void dispatchRequest(final AttachedDeviceContext context, final Socket s,
                                 final ByteBuffer buff, final UsbIpSubmitUrb msg) {
        context.requestPool.submit(new Runnable() {
            @Override
            public void run() {
                UsbIpSubmitUrbReply reply = new UsbIpSubmitUrbReply(
                        msg.seqNum, msg.devId, msg.direction, msg.ep);

                if (msg.direction == UsbIpDevicePacket.USBIP_DIR_IN) {
                    reply.inData = buff.array();
                }

                if (UsbConstants.USB_ENDPOINT_XFER_BULK == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    int res;
                    do {
                        res = XferUtils.doBulkTransfer(context.devConn, buff.array(), 1000);
                        if (context.requestPool.isShutdown()) return;
                        if (!context.activeMessages.contains(msg)) return;
                    } while (res == -110);

                    if (!context.activeMessages.remove(msg)) return;

                    if (res < 0) {
                        reply.status = res;
                    } else {
                        reply.actualLength = res;
                        reply.status = ProtoDefs.ST_OK;
                    }
                    sendReply(s, reply, reply.status);
                } else {
                    context.activeMessages.remove(msg);
                    server.killClient(s);
                }
            }
        });
    }

    @Override
    public void submitUrbRequest(Socket s, UsbIpSubmitUrb msg) {
        UsbIpSubmitUrbReply reply = new UsbIpSubmitUrbReply(
                msg.seqNum, msg.devId, msg.direction, msg.ep);

        AttachedDeviceContext context = connections.get(0);
        if (context == null) { server.killClient(s); return; }

        GenericDeviceConnection devConn = context.devConn;

        if (msg.ep == 0) {
            ByteBuffer bb = ByteBuffer.wrap(msg.setup).order(ByteOrder.LITTLE_ENDIAN);
            byte  requestType = bb.get();
            byte  request     = bb.get();
            short value       = bb.getShort();
            short index       = bb.getShort();
            short length      = bb.getShort();

            System.out.printf("URB Request: %x %x %x %x %x\n", requestType, request, value, index, length);

            if (length != 0) reply.inData = new byte[length];

            context.activeMessages.add(msg);

            int res;
            if (!UsbControlHelper.handleInternalControlTransfer(context, requestType, request, value, index)) {
                do {
                    res = XferUtils.doControlTransfer(devConn, requestType, request, value, index,
                            (requestType & 0x80) != 0 ? reply.inData : msg.outData, length, 1000);
                    if (context.requestPool.isShutdown()) return;
                    if (!context.activeMessages.contains(msg)) return;
                } while (res == -110);
            } else {
                res = 0;
            }

            if (!context.activeMessages.remove(msg)) return;

            if (res < 0) {
                reply.status = res;
            } else {
                reply.actualLength = res;
                reply.status = ProtoDefs.ST_OK;
            }
            sendReply(s, reply, reply.status);
        } else {
            ByteBuffer buff = (msg.direction == UsbIpDevicePacket.USBIP_DIR_IN)
                    ? ByteBuffer.allocate(msg.transferBufferLength)
                    : ByteBuffer.wrap(msg.outData);
            context.activeMessages.add(msg);
            dispatchRequest(context, s, buff, msg);
        }
    }

    @Override
    public UsbDeviceInfo getDeviceByBusId(String busId) { return deviceInfo; }

    @Override
    public boolean attachToDevice(Socket s, String busId) {
        if (connections.size() > 0) return false;

        float regionW = activeRegion != null ? activeRegion.width()  : screenWidth;
        float regionH = activeRegion != null ? activeRegion.height() : screenHeight;
        int widthMm   = Math.round(regionW / screenXdpi * 25.4f);
        int heightMm  = Math.round(regionH / screenYdpi * 25.4f);
        GenericDeviceConnection devConn = new GenericDeviceConnection(screenWidth, screenHeight, widthMm, heightMm);
        devConn.barrelMapping = barrelMapping;

        AttachedDeviceContext context = new AttachedDeviceContext();
        context.devConn        = devConn;
        context.requestPool    = new ThreadPoolExecutor(1, 1, Long.MAX_VALUE, TimeUnit.DAYS,
                new LinkedBlockingQueue<>(), new ThreadPoolExecutor.DiscardPolicy());
        context.activeMessages = new HashSet<>();

        connections.put(0, context);
        socketMap.put(s, context);
        activeDevice = devConn;

        updateNotification();
        return true;
    }

    private void cleanupDetachedDevice() {
        AttachedDeviceContext context = connections.get(0);
        if (context == null) return;

        activeDevice = null;
        connections.clear();
        context.requestPool.shutdownNow();
        try {
            context.requestPool.awaitTermination(Long.MAX_VALUE, TimeUnit.DAYS);
        } catch (InterruptedException ignored) {}

        updateNotification();
    }

    @Override
    public void detachFromDevice(Socket s, String busId) { cleanupDetachedDevice(); }

    @Override
    public void cleanupSocket(Socket s) {
        if (socketMap.remove(s) != null) cleanupDetachedDevice();
    }

    @Override
    public void abortUrbRequest(Socket s, UsbIpUnlinkUrb msg) {
        AttachedDeviceContext context = socketMap.get(s);
        if (context == null) return;

        UsbIpUnlinkUrbReply reply = new UsbIpUnlinkUrbReply(
                msg.seqNum, msg.devId, msg.direction, msg.ep);

        boolean found = false;
        synchronized (context.activeMessages) {
            for (UsbIpSubmitUrb urbMsg : context.activeMessages) {
                if (msg.seqNumToUnlink == urbMsg.seqNum) {
                    context.activeMessages.remove(urbMsg);
                    found = true;
                    break;
                }
            }
        }
        sendReply(s, reply, found ? UsbIpSubmitUrb.USBIP_STATUS_URB_ABORTED : -22);
    }
}
