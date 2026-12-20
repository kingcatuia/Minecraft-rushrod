package vn.uiacat.umcp.core.mcp;

import java.util.Map;
import vn.uiacat.umcp.core.json.Json;

/** What the server tells clients about itself. */
public record ServerIdentity(String name, String title, String version, String instructions) {
    public Map<String, Object> toMap() {
        return Json.obj("name", name, "title", title, "version", version);
    }
}
