package de.wlanfunk;

/** IMA-ADPCM: viertelt die Datenmenge. Jedes Paket ist fuer sich dekodierbar, Verluste wirken nicht nach. */
final class Adpcm {
    static final int FRAME = 320, SIZE = 3 + FRAME / 2; // 20 ms bei 16 kHz
    private static final int[] INDEX = {-1, -1, -1, -1, 2, 4, 6, 8};
    private static final int[] STEP = new int[89];
    static {
        int[] s = {7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88,
                97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658,
                724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660,
                4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818,
                18500, 20350, 22385, 24623, 27086, 29794, 32767};
        System.arraycopy(s, 0, STEP, 0, 89);
    }

    private int value, index;

    byte[] encode(short[] in) {
        byte[] out = new byte[SIZE];
        out[0] = (byte) (value >> 8);
        out[1] = (byte) value;
        out[2] = (byte) index;
        for (int i = 0; i < FRAME; i++) {
            int d = in[i] - value, code = d < 0 ? 8 : 0, step = STEP[index];
            d = Math.abs(d);
            if (d >= step) { code |= 4; d -= step; }
            if (d >= step >> 1) { code |= 2; d -= step >> 1; }
            if (d >= step >> 2) code |= 1;
            advance(code);
            out[3 + i / 2] |= (byte) (i % 2 == 0 ? code : code << 4);
        }
        return out;
    }

    static short[] decode(byte[] in) {
        Adpcm a = new Adpcm();
        a.value = (short) ((in[0] << 8) | (in[1] & 0xFF));
        a.index = Math.max(0, Math.min(88, in[2]));
        short[] out = new short[FRAME];
        for (int i = 0; i < FRAME; i++) {
            a.advance((in[3 + i / 2] >> (i % 2 * 4)) & 15);
            out[i] = (short) a.value;
        }
        return out;
    }

    private void advance(int code) {
        int step = STEP[index], d = step >> 3;
        if ((code & 4) != 0) d += step;
        if ((code & 2) != 0) d += step >> 1;
        if ((code & 1) != 0) d += step >> 2;
        value = Math.max(-32768, Math.min(32767, (code & 8) != 0 ? value - d : value + d));
        index = Math.max(0, Math.min(88, index + INDEX[code & 7]));
    }
}
