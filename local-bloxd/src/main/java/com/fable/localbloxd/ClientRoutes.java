package com.fable.localbloxd;
public final class ClientRoutes {
    private ClientRoutes() {}
    public static String action(String path) {
        if (path == null || path.length() > 2048 || path.contains("..") || !path.startsWith("/")) return "unavailable";
        int end = path.indexOf('/',1);
        String part = path.substring(1,end < 0 ? path.length() : end);
        switch (part) {
        case "": case "index.html": case "game": case "play": case "worlds": return null;
        case "player": case "profile": case "account": return "profile";
        case "studio": return "studio";
        case "store": case "billing": return "store";
        case "custom-games": case "place": return "published";
        case "privacy-policy": case "terms-of-service": case "docs": case "shader-packs": return "document";
        default: return "unavailable";
        }
    }
    public static String asset(String name) {
        switch(name) {
        case "static/js/awn0ps.126.005fd049.chunk.js": return "static/js/awn0ps.125.2738bc21.chunk.js";
        case "static/js/awn0ps.132.485031a5.chunk.js": return "static/js/awn0ps.135.0bc6f37a.chunk.js";
        case "static/js/awn0ps.134.1ac37289.chunk.js": return "static/js/awn0ps.135.0bc6f37a.chunk.js";
        case "static/js/awn0ps.223.e69f5f4f.chunk.js": return "static/js/awn0ps.224.2945b668.chunk.js";
        case "static/js/awn0ps.265.1d1499cb.chunk.js": return "static/js/awn0ps.266.813016a2.chunk.js";
        case "static/js/awn0ps.268.36e81bcc.chunk.js": return "static/js/awn0ps.homeDesign.077231cd.chunk.js";
        case "static/js/awn0ps.272.6a9f8788.chunk.js": return "static/js/awn0ps.homeDesign.077231cd.chunk.js";
        case "static/js/awn0ps.274.c9208ce5.chunk.js": return "static/js/awn0ps.167.6158353b.chunk.js";
        case "static/js/awn0ps.286.cc62a7d0.chunk.js": return "static/js/awn0ps.111.e8c97edb.chunk.js";
        case "static/js/awn0ps.287.2bcf8f99.chunk.js": return "static/js/awn0ps.111.e8c97edb.chunk.js";
        case "static/js/awn0ps.353.413f7649.chunk.js": return "static/js/awn0ps.wasmClientTextIcons.cc90440c.chunk.js";
        case "static/js/awn0ps.clientGame-classic-smp2-smp2Client.2778bde1.chunk.js": return "static/js/awn0ps.clientGame-classic-classicClient.efff44c6.chunk.js";
        default: return name;
        }
    }
}
