package com.melocet.legacybridge;
import java.io.*; import java.util.zip.*;
public class NbtCheck {
    public static void main(String[] a) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (DataOutputStream o = new DataOutputStream(new GZIPOutputStream(bo))) {
            o.writeByte(10); o.writeUTF("");
              o.writeByte(10); o.writeUTF("SkullOwner");
                o.writeByte(8); o.writeUTF("Name"); o.writeUTF("Melocet");
                o.writeByte(11); o.writeUTF("Id"); o.writeInt(4); for (int i=0;i<4;i++) o.writeInt(i);
              o.writeByte(0);
              o.writeByte(10); o.writeUTF("display"); o.writeByte(8); o.writeUTF("Name"); o.writeUTF("§eHead"); o.writeByte(0);
            o.writeByte(0);
        }
        byte[] fixed = Nbt.fixItem(bo.toByteArray());
        DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(fixed)));
        System.out.println("root type " + in.readByte() + " name '" + in.readUTF() + "'");
        while (true) { int t = in.readByte(); if (t == 0) break; String k = in.readUTF();
            if (t == 8) System.out.println(k + " = string " + in.readUTF());
            else if (t == 10) { System.out.print(k + " = compound {"); while (true) { int tt = in.readByte(); if (tt==0) break; String kk = in.readUTF(); System.out.print(kk + ":" + (tt==8? in.readUTF() : "?")); } System.out.println("}"); }
        }
        System.out.println("skull tile: " + (Nbt.fixSkull(bo.toByteArray()) != null ? "ok" : "null"));
    }
}
