package org.illustro.picore.model;

/** A clickable 3D model part with hover glow, optional lit state, and press-sink direction. */
public record ButtonSpec(String action, int hoverArgb, DisplayContent normal, DisplayContent lit, String litWhen,
                         double depth, String label, double[] push, java.util.List<String> with) {

    /** The 1.11 shape (no {@code with}). */
    public ButtonSpec(String action, int hoverArgb, DisplayContent normal, DisplayContent lit, String litWhen,
                      double depth, String label, double[] push) {
        this(action, hoverArgb, normal, lit, litWhen, depth, label, push, java.util.List.of());
    }

    /** Part names that sink together with this button when it is pressed (its icon, its cap label). */
    public java.util.List<String> with() { return with == null ? java.util.List.of() : with; }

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
