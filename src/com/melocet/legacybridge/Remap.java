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
            case 171: id = 72; meta = 2; break;                              // carpet -> wooden pressure plate (thin); meta 2 looks unpressed and marks it a carpet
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

    // ---- 1.3.x and older (protocols 39/29/23/22): applied on top of the 1.4.2 result ----

    /** Ids below 95 that {@link #blockOld} changes (the chunk fast path must not skip them). */
    static boolean touchedOld(int id) { return id == 5 || id == 6 || id == 17 || id == 18 || id == 24 || id == 44 || id == 53 || id == 67; }

    /** A 1.4.2 block (id << 4 | meta) as 1.3.x (39), 1.2.5 (29), 1.1 (23) or 1.0 (22) draws it. */
    static int blockOld(int r, int cp) {
        int id = r >> 4, meta = r & 15;
        switch (id) {   // 1.4.2 blocks
            case 137: id = 7; meta = 0; break;                                // command block -> bedrock
            case 138: id = 20; meta = 0; break;                               // beacon -> glass
            case 139: id = 85; meta = 0; break;                               // wall -> fence
            case 140:                                                         // flower pot -> the plant in it
                switch (meta) {
                    case 1 -> { id = 38; meta = 0; } case 2 -> { id = 37; meta = 0; }
                    case 3, 4, 5, 6 -> { id = 6; meta -= 3; }
                    case 7 -> { id = 40; meta = 0; } case 8 -> { id = 39; meta = 0; } case 9 -> { id = 81; meta = 0; }
                    case 10 -> { id = 32; meta = 0; } case 11 -> { id = 31; meta = 2; }
                    default -> { id = 0; meta = 0; }
                }
                break;
            case 141: case 142: id = 59; break;                               // carrots, potatoes -> wheat
            case 143: id = 77; break;                                         // wooden button -> stone button
            case 144: id = 0; meta = 0; break;                                // skull
            case 145: id = 42; meta = 0; break;                               // anvil -> iron block
            default:
        }
        if (cp < 39) {   // 1.3 blocks
            switch (id) {
                case 125: id = 5; meta &= 3; break;                           // double wooden slab -> planks
                case 126: id = 44; meta = 2; break;                           // wooden slab -> old wooden stone slab
                case 127: case 131: case 132: id = 0; meta = 0; break;        // cocoa, tripwire
                case 128: case 134: case 135: case 136: id = 53; meta &= 3; break;   // new stairs -> oak stairs
                case 129: id = 56; meta = 0; break;                           // emerald ore -> diamond ore
                case 130: id = 54; break;                                     // ender chest -> chest
                case 133: id = 35; meta = 5; break;                           // emerald block -> lime wool
                case 53: case 67: case 108: case 109: case 114: meta &= 3; break;   // no upside-down stairs
                case 44: meta &= 7; break;                                    // no top-half slabs
                case 17: meta &= 3; break;                                    // no log orientation
                default:
            }
        }
        if (cp == 28 && (id == 5 || id == 24)) meta = 0;                      // 1.2.1-1.2.3: one kind of planks and sandstone
        if (cp < 28) {   // 1.2 blocks
            switch (id) {
                case 5: case 24: meta = 0; break;                             // wood planks, sandstone kinds
                case 6: if ((meta & 3) == 3) meta &= 8; break;                // jungle sapling
                case 17: if (meta == 3) meta = 0; break;                      // jungle log
                case 18: if ((meta & 3) == 3) meta &= 12; break;              // jungle leaves
                case 98: if (meta == 3) meta = 0; break;                      // chiseled stone bricks
                case 123: id = 35; meta = 12; break;                          // redstone lamp -> brown wool / glowstone
                case 124: id = 89; meta = 0; break;
                default:
            }
        }
        return id << 4 | (meta & 15);
    }

    /** A 1.4.2 item (id << 16 | damage) as 1.3.x and older know it. */
    static int itemOld(int r, int cp) {
        int id = r >>> 16, damage = r & 0xFFFF;
        if (id > 0 && id < 256) {
            if (id == 131 && cp < 39) return 69 << 16;                       // tripwire hook -> lever
            if (id == 123 && cp < 28) return 89 << 16;                       // redstone lamp -> glowstone
            int b = blockOld(id << 4 | (damage & 15), cp);
            if (b >> 4 == 0) return 1 << 16;                                  // no block item left: stone
            return (b >> 4) << 16 | (b & 15);
        }
        switch (id) {   // 1.4.2 items
            case 389: id = 321; damage = 0; break;                            // item frame -> painting
            case 390: id = 336; damage = 0; break;                            // flower pot -> brick
            case 391: case 392: id = 260; damage = 0; break;                  // carrot, potato -> apple
            case 393: id = 297; damage = 0; break;                            // baked potato -> bread
            case 394: id = 375; damage = 0; break;                            // poisonous potato -> spider eye
            case 395: id = 358; damage = 0; break;                            // empty map -> map
            case 396: id = 322; damage = 0; break;                            // golden carrot -> golden apple
            case 397: id = damage <= 1 ? 352 : 86; damage = 0; break;         // skulls -> bone / pumpkin
            case 398: id = 346; break;                                        // carrot on a stick -> fishing rod
            case 399: id = 264; damage = 0; break;                            // nether star -> diamond
            case 400: id = 357; damage = 0; break;                            // pumpkin pie -> cookie
            case 383: if (damage == 65) damage = 93; else if (damage == 66) damage = 120; break;   // bat, witch eggs
            default:
        }
        if (cp < 39) {   // 1.3 items
            switch (id) {
                case 322: damage = 0; break;                                  // enchanted golden apple
                case 386: case 387: id = 340; damage = 0; break;              // book and quill, written book -> book
                case 388: id = 351; damage = 10; break;                       // emerald -> lime dye
                default:
            }
        }
        if (cp < 28) {   // 1.2 items
            switch (id) {
                case 384: id = 374; damage = 0; break;                        // bottle o' enchanting -> glass bottle
                case 385: id = 263; damage = 0; break;                        // fire charge -> coal
                case 383: if (damage == 98) damage = 95; break;               // ocelot egg -> wolf egg
                default:
            }
        }
        if (cp < 23 && id == 383) { id = 344; damage = 0; }                   // 1.0: no spawn eggs
        return id << 16 | (damage & 0xFFFF);
    }

    /** 1.2.5 and older send a slot's NBT only after these (damageable) items. */
    static boolean oldNbt(int id) {
        return (id >= 256 && id <= 259) || id == 261 || (id >= 267 && id <= 279) || (id >= 283 && id <= 286)
                || (id >= 290 && id <= 294) || (id >= 298 && id <= 317) || id == 346 || id == 359;
    }

    /** Map base colors 1.4-1.6 know: 0 none, 1 grass, 2 sand, 3 cloth, 4 fire, 5 ice, 6 iron, 7 plant, 8 snow, 9 clay, 10 dirt, 11 stone, 12 water, 13 wood. */
    private static final int[] OLD_MAP = {0, 0x7FB238, 0xF7E9A3, 0xA7A7A7, 0xFF0000, 0xA0A0FF, 0xA7A7A7, 0x007C00, 0xFFFFFF, 0xA4A8B8, 0xB76A2F, 0x707070, 0x4040FF, 0x685332};

    /** Newer map base colors (1.7 and later), by id, to find the nearest old one. */
    private static final int[] NEW_MAP = {0, 0x7FB238, 0xF7E9A3, 0xC7C7C7, 0xFF0000, 0xA0A0FF, 0xA7A7A7, 0x007C00, 0xFFFFFF, 0xA4A8B8,
            0x976D4D, 0x707070, 0x4040FF, 0x8F7748, 0xFFFCF5, 0xD87F33, 0xB24CD8, 0x6699D8, 0xE5E533, 0x7FCC19,
            0xF27FA5, 0x4C4C4C, 0x999999, 0x4C7F99, 0x7F3FB2, 0x334CB2, 0x664C33, 0x667F33, 0x993333, 0x191919,
            0xFAEE4D, 0x5CDBD5, 0x4A80FF, 0x00D93A, 0x815631, 0x700200, 0xD1B1A1, 0x9F5224, 0x95576C, 0x706C8A,
            0xBA8524, 0x677535, 0xA04D4E, 0x392923, 0x876B62, 0x575C5C, 0x7A4958, 0x4C3E5C, 0x4C3223, 0x4C522A,
            0x8E3C2E, 0x251610, 0xBD3031, 0x943F61, 0x5C191D, 0x167E86, 0x3A8E8C, 0x562C3E, 0x14B485, 0x646464,
            0xD8AF93, 0x7FA796};

    /** Map pixel byte (base * 4 + shade) to one a 1.4-1.6 client can draw. */
    private static final byte[] MAP_PIXEL = new byte[256];
    static {
        for (int v = 0; v < 256; v++) {
            int base = v >> 2, shade = v & 3;
            if (base < OLD_MAP.length) { MAP_PIXEL[v] = (byte) v; continue; }
            int rgb = base < NEW_MAP.length ? NEW_MAP[base] : 0x707070;
            int best = 11, bd = Integer.MAX_VALUE;
            for (int i = 1; i < OLD_MAP.length; i++) {
                int dr = (rgb >> 16 & 255) - (OLD_MAP[i] >> 16 & 255), dg = (rgb >> 8 & 255) - (OLD_MAP[i] >> 8 & 255), db = (rgb & 255) - (OLD_MAP[i] & 255);
                int dist = 2 * dr * dr + 4 * dg * dg + 3 * db * db;
                if (dist < bd) { bd = dist; best = i; }
            }
            MAP_PIXEL[v] = (byte) (best * 4 + shade);
        }
    }

    /** Rewrites map pixels from {@code from} on, in place. */
    static void mapColors(byte[] d, int from) {
        for (int i = from; i < d.length; i++) d[i] = MAP_PIXEL[d[i] & 255];
    }
}
