package vn.uiacat.umcp.paper;

/** Shortens secrets for places where only a hint should appear (console, chat text next to a copy button). */
public final class Mask {
    private Mask() {
    }

    /** "AbCdEfGhIjKlMn" becomes "AbCd…KlMn"; anything short is hidden completely. */
    public static String middle(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        if (value.length() <= 12) {
            return "…";
        }
        return value.substring(0, 4) + "…" + value.substring(value.length() - 4);
    }

    /** The URL with the secret endpoint id shortened, or the URL itself when there is no id in it. */
    public static String url(String url, String endpointId) {
        if (url == null) {
            return "";
        }
        if (endpointId == null || endpointId.isEmpty()) {
            return url;
        }
        return url.replace(endpointId, middle(endpointId));
    }
}
