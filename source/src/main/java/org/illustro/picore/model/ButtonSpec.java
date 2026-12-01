package org.illustro.picore.model;

/** A clickable 3D model part with hover glow, optional lit state, and press-sink direction. */
public record ButtonSpec(String action, int hoverArgb, DisplayContent normal, DisplayContent lit, String litWhen,
                         double depth, String label, double[] push) {

    public boolean hasLit() { return lit != null && litWhen != null; }

    public static double[] direction(String name) {
        if (name == null) return new double[]{0, 0, 1};
        return switch (name.trim().toLowerCase()) {
            case "out", "forward" -> new double[]{0, 0, -1};
            case "down" -> new double[]{0, -1, 0};
            case "up" -> new double[]{0, 1, 0};
            case "left" -> new double[]{1, 0, 0};
            case "right" -> new double[]{-1, 0, 0};
            default -> new double[]{0, 0, 1};
        };
    }
}
