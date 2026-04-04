package org.cgutman.usbip.usb;

import android.hardware.usb.UsbConfiguration;
import android.hardware.usb.UsbInterface;

import org.cgutman.usbip.service.TabletData;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Generic HID digitizer over USB/IP.
 *
 * Exposes a standard pen digitizer using HID usages that hid-input.c maps
 * natively to evdev ABS_X / ABS_Y / BTN_TOUCH / BTN_TOOL_PEN / etc.
 * No OTD or special PC-side driver needed. Physical dimensions are derived
 * from the active region (or full screen) using screen DPI.
 *
 * Report format (10 bytes):
 *   byte 0:  Report ID (1)
 *   byte 1:  flags — bit0=InRange, bit1=TipSwitch, bit2=BarrelSwitch, bit3=SecondaryBarrel, bits4-7=pad
 *   bytes 2-3: X  uint16 LE  (0 .. screenWidth-1)
 *   bytes 4-5: Y  uint16 LE  (0 .. screenHeight-1)
 *   bytes 6-7: Pressure uint16 LE  (0 .. 4095)
 *   byte 8:  TiltX  int8  (-90 .. +90)
 *   byte 9:  TiltY  int8  (-90 .. +90)
 */
public class GenericDeviceConnection {

    public static final int REPORT_SIZE = 10;

    /** 0 = BTN_STYLUS (right click), 1 = BTN_STYLUS2 (middle click) */
    public volatile int barrelMapping = 0;

    public final LinkedBlockingQueue<TabletData> pendingData = new LinkedBlockingQueue<>();
    private final TabletData lastData = new TabletData();

    private final ByteBuffer descriptor;
    private final ByteBuffer configuration;
    private final ByteBuffer hidReport;

    public final int logicalMaxX;
    public final int logicalMaxY;

    public GenericDeviceConnection(int screenWidth, int screenHeight, int widthMm, int heightMm) {
        logicalMaxX = screenWidth - 1;
        logicalMaxY = screenHeight - 1;

        hidReport = buildHidDescriptor(logicalMaxX, logicalMaxY, widthMm, heightMm);

        descriptor = ByteBuffer.allocate(UsbDeviceDescriptor.DESCRIPTOR_SIZE);
        descriptor.order(ByteOrder.LITTLE_ENDIAN);
        descriptor
                .put((byte) UsbDeviceDescriptor.DESCRIPTOR_SIZE)
                .put((byte) 1)           // bDescriptorType: Device
                .putShort((short) 0x0110) // bcdUSB 1.1
                .put((byte) 0)           // bDeviceClass (at interface level)
                .put((byte) 0)           // bDeviceSubClass
                .put((byte) 0)           // bDeviceProtocol
                .put((byte) 8)           // bMaxPacketSize0
                .putShort((short) 5824)  // idVendor  (0x16C0)
                .putShort((short) 1501)  // idProduct (0x05DD — distinct from OTD app)
                .putShort((short) 0)     // bcdDevice
                .put((byte) 0)           // iManufacturer
                .put((byte) 0)           // iProduct
                .put((byte) 0)           // iSerialNumber
                .put((byte) 1);          // bNumConfigurations

        // Configuration: 9 (config) + 9 (interface) + 9 (HID class) + 7 (endpoint) = 34 bytes
        configuration = ByteBuffer.allocate(0x22);
        configuration.order(ByteOrder.LITTLE_ENDIAN);
        configuration
                .put((byte) 9).put((byte) 2).putShort((short) 0x22)
                .put((byte) 1).put((byte) 1).put((byte) 0).put((byte) 0x80).put((byte) 0x32);
        configuration
                .put((byte) 9).put((byte) 4)
                .put((byte) 0).put((byte) 0).put((byte) 1)
                .put((byte) 0x03)  // bInterfaceClass: HID
                .put((byte) 0x00)  // bInterfaceSubClass: none (not boot interface)
                .put((byte) 0x00)  // bInterfaceProtocol: none
                .put((byte) 0);
        configuration
                .put((byte) 9).put((byte) 0x21)
                .putShort((short) 0x0111)  // bcdHID 1.11
                .put((byte) 0).put((byte) 1).put((byte) 0x22)
                .putShort((short) hidReport.capacity());
        configuration
                .put((byte) 7).put((byte) 5)
                .put((byte) 0x81)           // EP1 IN
                .put((byte) 3)              // Interrupt
                .putShort((short) REPORT_SIZE)
                .put((byte) 1);             // bInterval 1ms
    }

    /**
     * Builds a 126-byte HID report descriptor for a pen digitizer with runtime
     * logical extents and physical dimensions, using standard usages that
     * hid-input.c maps to evdev — including resolution so libinput accepts it.
     *
     * Physical unit: 10^-1 cm = 1 mm  (Unit=cm, UnitExponent=-1)
     */
    private static ByteBuffer buildHidDescriptor(int maxX, int maxY, int widthMm, int heightMm) {
        // Size breakdown:
        //   Header                  : 10
        //   Status flags + padding  : 24
        //   X axis (with phys dims) : 26
        //   Y axis (with phys dims) : 18
        //   Pressure (reset phys)   : 22
        //   Tilt X                  : 12
        //   Tilt Y                  : 12
        //   End collections         :  2
        //   Total                   : 126
        ByteBuffer b = ByteBuffer.allocate(126);
        b.order(ByteOrder.LITTLE_ENDIAN);

        // Header
        b.put((byte)0x05).put((byte)0x0D)  // Usage Page (Digitizer)
         .put((byte)0x09).put((byte)0x02)  // Usage (Pen)
         .put((byte)0xA1).put((byte)0x01)  // Collection (Application)
         .put((byte)0xA1).put((byte)0x02)  // Collection (Logical)
         .put((byte)0x85).put((byte)0x01); // Report ID (1)

        // Byte 1 — 4 status bits + 4 padding bits
        b.put((byte)0x09).put((byte)0x32)  // Usage (In Range)         → BTN_TOOL_PEN
         .put((byte)0x09).put((byte)0x42)  // Usage (Tip Switch)       → BTN_TOUCH
         .put((byte)0x09).put((byte)0x44)  // Usage (Barrel Switch)    → BTN_STYLUS
         .put((byte)0x09).put((byte)0x5A)  // Usage (Secondary Barrel) → BTN_STYLUS2
         .put((byte)0x15).put((byte)0x00)  // Logical Min (0)
         .put((byte)0x25).put((byte)0x01)  // Logical Max (1)
         .put((byte)0x75).put((byte)0x01)  // Report Size (1 bit)
         .put((byte)0x95).put((byte)0x04)  // Report Count (4)
         .put((byte)0x81).put((byte)0x02)  // Input (Data, Var, Abs)
         .put((byte)0x75).put((byte)0x04)  // Report Size (4) — padding
         .put((byte)0x95).put((byte)0x01)  // Report Count (1)
         .put((byte)0x81).put((byte)0x03); // Input (Const)

        // Bytes 2-3 — X
        // Physical unit: 10^-1 cm = 1 mm → resolution = maxX / widthMm (px/mm)
        b.put((byte)0x05).put((byte)0x01)  // Usage Page (Generic Desktop)
         .put((byte)0x09).put((byte)0x30)  // Usage (X)                → ABS_X
         .put((byte)0x15).put((byte)0x00)  // Logical Min (0)
         .put((byte)0x27)                  // Logical Max (4-byte)
         .put((byte)(maxX & 0xFF)).put((byte)((maxX >> 8) & 0xFF))
         .put((byte)((maxX >> 16) & 0xFF)).put((byte)((maxX >> 24) & 0xFF))
         .put((byte)0x35).put((byte)0x00)  // Physical Min (0)
         .put((byte)0x46)                  // Physical Max (2-byte, mm)
         .put((byte)(widthMm & 0xFF)).put((byte)((widthMm >> 8) & 0xFF))
         .put((byte)0x55).put((byte)0x0F)  // Unit Exponent (-1 → 10^-1 cm = 1 mm)
         .put((byte)0x65).put((byte)0x11)  // Unit (SI Linear, centimetres)
         .put((byte)0x75).put((byte)0x10)  // Report Size (16)
         .put((byte)0x95).put((byte)0x01)  // Report Count (1)
         .put((byte)0x81).put((byte)0x02); // Input (Data, Var, Abs)

        // Bytes 4-5 — Y (Unit/UnitExp carry from X; only Physical Max differs)
        b.put((byte)0x09).put((byte)0x31)  // Usage (Y)                → ABS_Y
         .put((byte)0x15).put((byte)0x00)  // Logical Min (0)
         .put((byte)0x27)                  // Logical Max (4-byte)
         .put((byte)(maxY & 0xFF)).put((byte)((maxY >> 8) & 0xFF))
         .put((byte)((maxY >> 16) & 0xFF)).put((byte)((maxY >> 24) & 0xFF))
         .put((byte)0x46)                  // Physical Max (2-byte, mm)
         .put((byte)(heightMm & 0xFF)).put((byte)((heightMm >> 8) & 0xFF))
         .put((byte)0x75).put((byte)0x10)  // Report Size (16)
         .put((byte)0x95).put((byte)0x01)  // Report Count (1)
         .put((byte)0x81).put((byte)0x02); // Input (Data, Var, Abs)

        // Bytes 6-7 — Pressure → ABS_PRESSURE
        // Reset Physical Max and Unit back to 0/None after X/Y used mm units
        b.put((byte)0x05).put((byte)0x0D)  // Usage Page (Digitizer)
         .put((byte)0x09).put((byte)0x30)  // Usage (Tip Pressure)
         .put((byte)0x15).put((byte)0x00)  // Logical Min (0)
         .put((byte)0x26).put((byte)0xFF).put((byte)0x0F) // Logical Max (4095)
         .put((byte)0x46).put((byte)0x00).put((byte)0x00) // Physical Max (0 — reset)
         .put((byte)0x55).put((byte)0x00)  // Unit Exponent (0 — reset)
         .put((byte)0x65).put((byte)0x00)  // Unit (None — reset)
         .put((byte)0x75).put((byte)0x10)  // Report Size (16)
         .put((byte)0x95).put((byte)0x01)  // Report Count (1)
         .put((byte)0x81).put((byte)0x02); // Input (Data, Var, Abs)

        // Byte 8 — Tilt X → ABS_TILT_X
        b.put((byte)0x09).put((byte)0x3D)  // Usage (X Tilt)
         .put((byte)0x15).put((byte)0xA6)  // Logical Min (-90)
         .put((byte)0x25).put((byte)0x5A)  // Logical Max (+90)
         .put((byte)0x75).put((byte)0x08)  // Report Size (8)
         .put((byte)0x95).put((byte)0x01)  // Report Count (1)
         .put((byte)0x81).put((byte)0x02); // Input (Data, Var, Abs)

        // Byte 9 — Tilt Y → ABS_TILT_Y
        b.put((byte)0x09).put((byte)0x3E)  // Usage (Y Tilt)
         .put((byte)0x15).put((byte)0xA6)  // Logical Min (-90)
         .put((byte)0x25).put((byte)0x5A)  // Logical Max (+90)
         .put((byte)0x75).put((byte)0x08)  // Report Size (8)
         .put((byte)0x95).put((byte)0x01)  // Report Count (1)
         .put((byte)0x81).put((byte)0x02); // Input (Data, Var, Abs)

        b.put((byte)0xC0) // End Collection (Logical)
         .put((byte)0xC0); // End Collection (Application)

        return b;
    }

    public void close() {}

    public boolean setInterface(UsbInterface intf) {
        return true;
    }

    public boolean setConfiguration(UsbConfiguration config) {
        return true;
    }

    public int controlTransfer(int requestType, int request, int value, int index,
                               byte[] buffer, int length, int timeout) {
        if (requestType == 0x80) {
            if (request == 0x06) {
                if (value == 0x100) { // Device descriptor
                    descriptor.rewind();
                    descriptor.get(buffer, 0, UsbDeviceDescriptor.DESCRIPTOR_SIZE);
                    return UsbDeviceDescriptor.DESCRIPTOR_SIZE;
                } else if (value == 0x200) { // Configuration descriptor
                    configuration.rewind();
                    configuration.get(buffer, 0, length);
                    return length;
                }
            } else if (request == 0x00) { // Get Status
                buffer[0] = 1;
                buffer[1] = 0;
                return 2;
            }
        } else if (requestType == 0x81) {
            if (request == 0x06 && value == 0x2200) { // HID Report Descriptor
                int len = Math.min(length, hidReport.capacity());
                hidReport.rewind();
                hidReport.get(buffer, 0, len);
                return len;
            }
        } else if (requestType == 0x21) {
            if (request == 0x0a) { // Set Idle
                return 0;
            }
        }
        return 0;
    }

    public int bulkTransfer(byte[] buffer, int length, int timeout) {
        if (length != REPORT_SIZE) return 0;

        TabletData data;
        try {
            data = pendingData.poll(timeout, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            return -110;
        }
        if (data == null) return -110;

        lastData.penInRange          = data.penInRange;
        lastData.x                   = data.x;
        lastData.y                   = data.y;
        lastData.pressure            = data.pressure;
        lastData.tiltX               = data.tiltX;
        lastData.tiltY               = data.tiltY;
        lastData.buttonPrimaryPressed   = data.buttonPrimaryPressed;
        lastData.buttonSecondaryPressed = data.buttonSecondaryPressed;

        ByteBuffer out = ByteBuffer.wrap(buffer);
        out.order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 1); // Report ID

        // Flags: bit0=InRange, bit1=TipSwitch, bit2=Barrel, bit3=SecondaryBarrel, bits4-7=pad
        byte flags = 0;
        if (lastData.penInRange)             flags |= 0x01;
        if (lastData.pressure > 0)           flags |= 0x02; // tip is touching
        if (lastData.buttonPrimaryPressed)   flags |= (barrelMapping == 0) ? 0x04 : 0x08;
        if (lastData.buttonSecondaryPressed) flags |= 0x08;
        out.put(flags);

        out.putShort((short) lastData.x);
        out.putShort((short) lastData.y);
        out.putShort((short) lastData.pressure);
        out.put((byte) lastData.tiltX);
        out.put((byte) lastData.tiltY);
        return length;
    }

}
