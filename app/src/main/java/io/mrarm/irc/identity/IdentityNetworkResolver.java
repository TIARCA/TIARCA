package io.mrarm.irc.identity;

import java.util.Locale;

/** Resolves the durable IEv2 network namespace without using a connection endpoint. */
public final class IdentityNetworkResolver {
    public enum Source { SERVER, PERSISTED, CATALOG, MANUAL, CONFLICT }

    public static final class Result {
        public final String value;
        public final String namespace;
        public final Source source;

        private Result(String value, Source source) {
            this.value = value;
            this.namespace = value.isEmpty() ? "" : namespace(value);
            this.source = source;
        }

        public boolean resolved() { return !namespace.isEmpty(); }
        public boolean conflict() { return source == Source.CONFLICT; }
    }

    private IdentityNetworkResolver() {}

    /** IRC NETWORK is a single protocol token; ROOT avoids device-locale drift. */
    public static String normalize(String value) {
        if (value == null) return "";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.length() > 128) return "";
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (Character.isISOControl(c) || Character.isWhitespace(c)) return "";
        }
        return normalized;
    }

    public static String namespace(String value) {
        String normalized = normalize(value);
        if (normalized.isEmpty()) return "";
        // Keep the established SimosNap identity namespace and cloak rules.
        if ("simosnap".equals(normalized)) return IdentityRecognition.SIMOSNAP;
        return "network:" + normalized.length() + ":" + normalized;
    }

    /** A reported NETWORK is authoritative only when it agrees with a saved association. */
    public static Result resolve(String reported, String persisted, String catalog) {
        String server = normalize(reported);
        String known = normalize(persisted);
        String catalogValue = normalize(catalog);
        if (!server.isEmpty()) {
            if (!known.isEmpty() && !known.equals(server))
                return new Result("", Source.CONFLICT);
            return new Result(server, Source.SERVER);
        }
        if (!known.isEmpty()) return new Result(known, Source.PERSISTED);
        if (!catalogValue.isEmpty()) return new Result(catalogValue, Source.CATALOG);
        return new Result("", Source.MANUAL);
    }
}
