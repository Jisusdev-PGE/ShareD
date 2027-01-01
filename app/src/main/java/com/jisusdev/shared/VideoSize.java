package com.jisusdev.shared;

/** Reduce la pantalla manteniendo la proporción, en múltiplos de 16. */
final class VideoSize {
    static int[] fit(int width, int height, int longSide) {
        double scale = Math.min(1.0, (double) longSide / Math.max(width, height));
        return new int[] { align(width * scale), align(height * scale) };
    }

    private static int align(double v) {
        return Math.max(16, (int) Math.round(v / 16.0) * 16);
    }
}
