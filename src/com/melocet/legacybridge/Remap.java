package com.melocet.legacybridge;

/**
 * Blocks, items and biomes that 1.5.2 doesn't have, swapped for the closest thing it does
 * (1.5.2 tops out at block 158 and item 408, biomes 0-22).
 */
final class Remap {

    private Remap() {}

    /** Block id/meta as 1.5.2 can draw it, packed back as id << 4 | meta. */
    static int block(int id, int meta) { return block(id, meta, false); }

    /** six: the client is 1.6, which already has stained clay, hay, carpet, hardened clay and coal blocks. */
    static int block(int id, int meta, boolean six) {
        if (six && (id == 159 || (id >= 170 && id <= 173))) return id << 4 | (meta & 15);
        switch (id) {
            case 3: if (meta == 2) meta = 0; break;                          // podzol
            case 5: if (meta > 3) meta = 0; break;                           // acacia, dark oak planks
            case 6: if ((meta & 7) > 3) meta &= 8; break;                    // new saplings
            case 12: meta = 0; break;                                        // red sand
            case 38: meta = 0; break;                                        // new flowers
            case 95: id = 20; meta = 0; break;                               // stained glass (95 is the locked chest in 1.5)
            case 97: if (meta > 2) meta = 2; break;                          // more silverfish stones
            case 125: if ((meta & 7) > 3) meta = 0; break;                   // acacia/dark oak double slab
            case 126: if ((meta & 7) > 3) meta &= 8; break;                  // acacia/dark oak slab
            case 159: id = 35; break;                                        // stained clay -> wool, same colors
            case 160: id = 102; meta = 0; break;                             // stained glass pane
            case 161: id = 18; meta &= 0xC; break;                           // leaves2
            case 162: id = 17; meta &= 0xC; break;                           // log2
            case 163: case 164: id = 53; break;                              // acacia, dark oak stairs
            case 170: id = 35; meta = 4; break;                              // hay bale -> yellow wool
            case 171: id = 72; meta = 0; break;                              // carpet -> wooden pressure plate (thin)
            case 172: id = 82; meta = 0; break;                              // hardened clay -> clay
            case 173: id = 49; meta = 0; break;                              // coal block -> obsidian
            case 174: id = 79; meta = 0; break;                              // packed ice
            case 175:                                                        // double plants
                if ((meta & 8) != 0) { id = 0; meta = 0; break; }
                switch (meta) {
                    case 2 -> { id = 31; meta = 1; }
                    case 3 -> { id = 31; meta = 2; }
                    case 0 -> { id = 37; meta = 0; }
                    default -> { id = 38; meta = 0; }
                }
                break;
            default:
                if (id > (six ? 173 : 158)) { id = 1; meta = 0; }            // anything newer: stone
        }
        return id << 4 | (meta & 15);
    }

    /** Item id/damage as 1.5.2 knows it, packed as id << 16 | damage. */
    static int item(int id, int damage) { return item(id, damage, false); }

    static int item(int id, int damage, boolean six) {
        if (id < 256) {
            if (id == 0) return 0;
            int b = block(id, damage, six);
            int nid = b >> 4, nmeta = b & 15;
            if (nid == 0) { nid = 31; nmeta = 1; }
            // blocks with no item form in 1.5 keep their usual stand-in
            return nid << 16 | nmeta;
        }
        switch (id) {
            case 349: case 350: damage = 0; break;                           // fish kinds
            case 383: if (damage == 100 && !six) damage = 92; break;          // horse egg -> cow egg
            case 417: case 418: case 419: if (!six) { id = 329; damage = 0; } break;   // horse armour -> saddle
            case 420: if (!six) { id = 287; damage = 0; } break;             // lead -> string
            case 421: if (!six) { id = 339; damage = 0; } break;             // name tag -> paper
            case 422: id = 328; damage = 0; break;                           // command block minecart -> minecart
            default:
                if (id > (six ? 421 : 408) && (id < 2256 || id > 2267)) { id = 1; damage = 0; }
        }
        return id << 16 | (damage & 0xFFFF);
    }

    /** 1.7 biomes (23-39, 129-167) to the 1.5 set (0-22). */
    static int biome(int b) {
        b &= 0xFF;
        if (b <= 22) return b;
        if (b >= 128) return biome(b - 128);
        return switch (b) {
            case 23 -> 21;          // jungle edge -> jungle
            case 24 -> 0;           // deep ocean -> ocean
            case 25, 26 -> 16;      // stone beach, cold beach -> beach
            case 27, 29 -> 4;       // birch forest, roofed forest -> forest
            case 28 -> 18;          // birch forest hills -> forest hills
            case 30, 32 -> 5;       // cold taiga, mega taiga -> taiga
            case 31, 33 -> 19;      // their hills -> taiga hills
            case 34 -> 3;           // extreme hills+ -> extreme hills
            case 35, 36 -> 1;       // savanna -> plains
            case 37, 38, 39 -> 2;   // mesa -> desert
            default -> 1;
        };
    }

    /** Mob types 1.5.2 doesn't have (1.6 horse) become a cow. */
    static int mob(int type, boolean six) {
        return type == 100 && !six ? 92 : type;
    }

    // ---- 1.4.x (protocols 47/49/51): applied on top of the 1.5.2 result ----

    /** A 1.5.2 block (id << 4 | meta) as 1.4.x draws it. */
    static int block14(int r, int proto) {
        int id = r >> 4, meta = r & 15;
        switch (id) {
            case 23: case 158: id = 23; meta &= 7; if (meta < 2) meta = 3; break;  // dropper -> dispenser; 1.4 can't face up/down
            case 146: id = 54; break;                                        // trapped chest -> chest
            case 147: case 148: id = 70; meta = meta > 0 ? 1 : 0; break;     // weighted plates -> stone plate
            case 149: id = 93; meta &= 3; break;                             // comparator -> repeater
            case 150: id = 94; meta &= 3; break;
            case 151: id = 126; meta = 0; break;                             // daylight sensor -> wooden slab
            case 152: id = 35; meta = 14; break;                             // redstone block -> red wool
            case 153: id = 87; meta = 0; break;                              // quartz ore -> netherrack
            case 154: id = 118; meta = 0; break;                             // hopper -> cauldron
            case 155: id = 80; meta = 0; break;                              // quartz block -> snow block
            case 156: id = 128; break;                                       // quartz stairs -> sandstone stairs
            case 157: id = 28; break;                                        // activator rail -> detector rail
            case 43: case 44:
                if ((meta & 7) == 7) meta = (meta & 8) | 1;                  // quartz slab -> sandstone slab
                if ((meta & 7) == 6 && proto < 51) meta = (meta & 8) | 4;    // nether brick slab (1.4.6) -> brick slab
                break;
            default:
        }
        return id << 4 | (meta & 15);
    }

    /** A 1.5.2 item (id << 16 | damage) as 1.4.x knows it. */
    static int item14(int r, int proto) {
        int id = r >>> 16, damage = r & 0xFFFF;
        if (id > 0 && id < 256) {
            if (id == 154) return 380 << 16;                                 // hopper -> cauldron item
            int b = block14(id << 4 | (damage & 15), proto);
            return (b >> 4) << 16 | (b & 15);
        }
        switch (id) {
            case 404: id = 356; break;                                       // comparator -> repeater
            case 405: id = 336; break;                                       // nether brick -> brick
            case 406: id = 337; break;                                       // nether quartz -> clay ball
            case 407: id = 328; break;                                       // TNT minecart -> minecart
            case 408: id = 342; break;                                       // hopper minecart -> chest minecart
            case 401: if (proto < 51) { id = 339; damage = 0; } break;        // firework rocket -> paper
            case 402: if (proto < 51) { id = 289; damage = 0; } break;        // firework star -> gunpowder
            case 403: if (proto < 51) { id = 340; damage = 0; } break;        // enchanted book -> book
            case 2267: if (proto < 49) id = 2256; break;                     // record "wait" -> "13"
            default:
        }
        return id << 16 | (damage & 0xFFFF);
    }
}
