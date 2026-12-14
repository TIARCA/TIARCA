package io.mrarm.irc.config;

import android.content.Context;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;

import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.irc.util.CommandAliasSyntaxParser;
import io.mrarm.irc.util.SimpleTextVariableList;

public class CommandAliasManager {

    public static Pattern mMatchVariablesRegex = Pattern.compile("(?<!\\\\)\\$\\{(.*?)\\}");

    public static final String ALIASES_PATH = "command_aliases.json";
    public static final Type USER_ALIASES_LIST_TYPE = new TypeToken<List<CommandAlias>>() {}.getType();

    public static final String VAR_CTCP_DELIM = "ctcp_delim";
    public static final String VAR_CTCP_DELIM_VALUE = "\001";

    public static final String VAR_CHANNEL = "channel";
    public static final String VAR_MYNICK = "nick";
    public static final String VAR_ARGS = "args";

    private static final SimpleTextVariableList sDefaultVariables;
    private static final List<CommandAlias> sDefaultAliases;

    private static CommandAliasManager sInstance;

    private Context mContext;
    private volatile List<CommandAlias> mUserAliases;

    static {
        sDefaultVariables = new SimpleTextVariableList();
        sDefaultVariables.set(VAR_CTCP_DELIM, VAR_CTCP_DELIM_VALUE);

        sDefaultAliases = new ArrayList<>();
        sDefaultAliases.add(CommandAlias.raw("raw", "<command...>", "${command}"));
        sDefaultAliases.add(CommandAlias.raw("quote", "<command...>", "${command}"));
        CommandAlias joinAlias = CommandAlias.raw("join", "<channels> [keys]", "JOIN ${channels} ${keys}");
        joinAlias.disableArgAutocomplete = true;
        sDefaultAliases.add(joinAlias);
        sDefaultAliases.add(CommandAlias.raw("part", "[channel] [message...]", "PART ${channel} :${message}"));
        sDefaultAliases.add(CommandAlias.raw("nick", "<new-nick>", "NICK ${new-nick}"));
        sDefaultAliases.add(CommandAlias.message("msg", "<target> <message...>", "${target}", "${message}"));
        sDefaultAliases.add(CommandAlias.message("me", "<message...>", "${channel}", "${ctcp_delim}ACTION ${message}${ctcp_delim}"));
        sDefaultAliases.add(CommandAlias.raw("kick", "[channel] <member> [message...]", "KICK ${channel} ${member} :${message}"));
        sDefaultAliases.add(CommandAlias.raw("mode", "<target> <modes> [args...]", "MODE ${target} ${modes} ${args}"));
        sDefaultAliases.add(CommandAlias.raw("topic", "[text...]", "TOPIC ${channel} :${text}"));
        sDefaultAliases.add(CommandAlias.raw("whois", "<user>", "WHOIS ${user}"));
        sDefaultAliases.add(CommandAlias.raw("away", "[message...]", "AWAY :${message}"));
        sDefaultAliases.add(CommandAlias.raw("quit", "[message...]", "QUIT :${message}"));

        // Direct IRC protocol commands. These intentionally pass their arguments through to the
        // server: support and network-specific semantics remain authoritative on the IRC server.
        addNativeRawAlias("whowas", "<user> [count] [server]", "WHOWAS");
        // ACCEPT requires every target to be explicitly added or removed (+nick / -nick).
        addNativeRawAlias("accept", "<users...>", "ACCEPT");
        addNativeRawAlias("invite", "<user> [channel]", "INVITE");
        addNativeRawAlias("ison", "<users...>", "ISON");
        addNativeRawAlias("userhost", "<users...>", "USERHOST");
        addNativeRawAlias("motd", "[server]", "MOTD");
        addNativeRawAlias("version", "[server]", "VERSION");
        addNativeRawAlias("time", "[server]", "TIME");
        addNativeRawAlias("admin", "[server]", "ADMIN");
        addNativeRawAlias("info", "[server]", "INFO");
        addNativeRawAlias("lusers", "[mask] [server]", "LUSERS");
        addNativeRawAlias("links", "[remote-server] [server-mask]", "LINKS");
        addNativeRawAlias("stats", "<query> [server]", "STATS");
        addNativeRawAlias("knock", "<channel> [message...]", "KNOCK");
        addNativeRawAlias("list", "[channels] [server]", "LIST");
        addNativeRawAlias("names", "[channels] [server]", "NAMES");
        addNativeRawAlias("who", "[mask] [flags]", "WHO");
    }

    private static void addNativeRawAlias(String name, String syntax, String command) {
        sDefaultAliases.add(CommandAlias.raw(name, syntax, command + " ${args}"));
    }

    public static synchronized CommandAliasManager getInstance(Context context) {
        if (sInstance == null)
            sInstance = new CommandAliasManager(context.getApplicationContext());
        return sInstance;
    }

    public static List<CommandAlias> getDefaultAliases() {
        return sDefaultAliases;
    }

    public CommandAliasManager(Context context) {
        mContext = context != null ? context.getApplicationContext() : null;
        mUserAliases = new java.util.concurrent.CopyOnWriteArrayList<>();
        if (mContext != null)
            loadUserSettings();
    }

    // Legacy backups used either a bare array or an object (including {}).
    static List<CommandAlias> prepareUserSettings(Reader reader) {
        JsonElement element = SettingsHelper.getGson().fromJson(reader, JsonElement.class);
        if (element == null || element.isJsonNull())
            throw new IllegalArgumentException("Invalid command alias settings");
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            if (!obj.has("userAliases")) {
                if (obj.size() == 0) return java.util.Collections.emptyList();
                throw new IllegalArgumentException("Missing command aliases");
            }
            element = obj.get("userAliases");
        }
        if (!element.isJsonArray())
            throw new IllegalArgumentException("Invalid command alias list");
        List<CommandAlias> loaded = SettingsHelper.getGson().fromJson(element, USER_ALIASES_LIST_TYPE);
        for (CommandAlias alias : loaded) {
            if (alias == null || alias.name == null || alias.syntax == null || alias.text == null
                    || alias.mode < CommandAlias.MODE_MESSAGE || alias.mode > CommandAlias.MODE_RAW
                    || (alias.mode == CommandAlias.MODE_MESSAGE && alias.channel == null)
                    || alias.getSyntaxParser() == null)
                throw new IllegalArgumentException("Invalid command alias");
        }
        return loaded;
    }

    synchronized void installUserSettings(List<CommandAlias> loaded) {
        mUserAliases = new java.util.concurrent.CopyOnWriteArrayList<>(loaded);
    }

    public void loadUserSettings(Reader reader) {
        try {
            installUserSettings(prepareUserSettings(reader));
        } catch (RuntimeException error) {
            android.util.Log.w("CommandAliases", "Invalid alias settings; preserving current rules", error);
        }
    }

    public void loadUserSettings() {
        android.util.AtomicFile file = new android.util.AtomicFile(new File(mContext.getFilesDir(), ALIASES_PATH));
        try (Reader reader = new BufferedReader(new java.io.InputStreamReader(
                file.openRead(), java.nio.charset.StandardCharsets.UTF_8))) {
            loadUserSettings(reader);
        } catch (IOException ignored) {
            // Missing on first launch, or temporarily unavailable.
        }
    }

    public List<CommandAlias> sanitizeUserAliases(List<?> input) {
        List<CommandAlias> result = new ArrayList<>();
        if (input == null)
            return result;
        for (Object item : input) {
            if (item == null)
                continue;
            if (item instanceof CommandAlias) {
                result.add((CommandAlias) item);
            } else {
                try {
                    JsonElement elem = SettingsHelper.getGson().toJsonTree(item);
                    CommandAlias alias = SettingsHelper.getGson().fromJson(elem, CommandAlias.class);
                    if (alias != null && alias.name != null)
                        result.add(alias);
                } catch (Exception ignored) {
                }
            }
        }
        return result;
    }

    public synchronized void saveUserSettings(Writer writer) {
        writeSettings(mUserAliases, writer);
    }

    private static void writeSettings(List<CommandAlias> aliases, Writer writer) {
        UserAliasesSettings settings = new UserAliasesSettings();
        settings.userAliases = new ArrayList<>(aliases);
        SettingsHelper.getGson().toJson(settings, writer);
    }

    public synchronized boolean saveUserSettings() {
        return persist(mUserAliases);
    }

    synchronized boolean restoreUserSettings(List<CommandAlias> prepared) {
        if (!persist(prepared)) return false;
        installUserSettings(prepared);
        return true;
    }

    private boolean persist(List<CommandAlias> aliases) {
        try {
            java.io.StringWriter writer = new java.io.StringWriter();
            writeSettings(aliases, writer);
            BackupManager.writeAtomic(new File(mContext.getFilesDir(), ALIASES_PATH),
                    writer.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return true;
        } catch (IOException | RuntimeException error) {
            android.util.Log.w("CommandAliases", "Unable to save aliases", error);
            return false;
        }
    }

    public static class UserAliasesSettings {
        public List<CommandAlias> userAliases;
    }

    public List<CommandAlias> getUserAliases() {
        if (mUserAliases == null)
            mUserAliases = new ArrayList<>();
        return mUserAliases;
    }

    public CommandAlias findCommandAlias(String name, String syntax) {
        for (CommandAlias a : mUserAliases) {
            if (a.name.equalsIgnoreCase(name) && a.syntax.equals(syntax))
                return a;
        }
        for (CommandAlias a : sDefaultAliases) {
            if (a.name.equalsIgnoreCase(name) && a.syntax.equals(syntax))
                return a;
        }
        return null;
    }

    public CommandAlias findCommandAlias(ServerConnectionData connectionData, String[] args) {
        for (CommandAlias a : mUserAliases) {
            if (a.name.equalsIgnoreCase(args[0]) && a.checkSyntaxMatches(connectionData, args))
                return a;
        }
        for (CommandAlias a : sDefaultAliases) {
            if (a.name.equalsIgnoreCase(args[0]) && a.checkSyntaxMatches(connectionData, args))
                return a;
        }
        return null;
    }

    private String processVariables(String str, SimpleTextVariableList variables) {
        Matcher matcher = mMatchVariablesRegex.matcher(str);
        StringBuffer buf = new StringBuffer();
        while (matcher.find()) {
            String text = matcher.group(1);
            String replaceWith = variables.get(text);
            if (replaceWith == null)
                replaceWith = sDefaultVariables.get(text);
            if (replaceWith == null)
                throw new RuntimeException("Unknown variable: " + text);
            matcher.appendReplacement(buf, Matcher.quoteReplacement(replaceWith));
        }
        matcher.appendTail(buf);
        return buf.toString();
    }

    public ProcessCommandResult processCommand(ServerConnectionData connectionData,
                                               String command, SimpleTextVariableList vars) {
        return processCommand(connectionData, command, vars, new ArrayList<>());
    }

    private ProcessCommandResult processCommand(ServerConnectionData connectionData,
                                               String command, SimpleTextVariableList vars,
                                               List<CommandAlias> aliasesStack) {
        if (command == null || command.trim().isEmpty()) return null;
        String[] args = command.split(" ");
        CommandAlias alias = findCommandAlias(connectionData, args);
        if (alias == null)
            return null;
        SimpleTextVariableList varsCopy = null;
        if (alias.mode == CommandAlias.MODE_CLIENT) {
            if (aliasesStack.contains(alias))
                throw new RuntimeException("Commands cannot be recursive");
            varsCopy = new SimpleTextVariableList(vars);
        }

        String[] argsVar = new String[args.length - 1];
        System.arraycopy(args, 1, argsVar, 0, argsVar.length);
        vars.set(VAR_ARGS, Arrays.asList(argsVar), " ");
        alias.getSyntaxParser().process(connectionData, args, 1, vars);
        String processedText = processVariables(alias.text, vars);
        if (alias.mode == CommandAlias.MODE_RAW) {
            return ProcessCommandResult.raw(processedText);
        } else if (alias.mode == CommandAlias.MODE_CLIENT) {
            if (processedText.startsWith("/"))
                processedText = processedText.substring(1);
            aliasesStack.add(alias);
            ProcessCommandResult ret;
            try {
                ret = processCommand(connectionData, processedText, varsCopy, aliasesStack);
            } finally {
                aliasesStack.remove(aliasesStack.size() - 1);
            }
            if (ret == null)
                throw new RuntimeException("Failed to process subcommand");
            return ret;
        } else if (alias.mode == CommandAlias.MODE_MESSAGE) {
            String processedChannel = processVariables(alias.channel, vars);
            return ProcessCommandResult.message(processedChannel, processedText);
        }
        throw new RuntimeException("Internal error");
    }

    public static class CommandAlias {
        public static final int MODE_MESSAGE = 0;
        public static final int MODE_CLIENT = 1;
        public static final int MODE_RAW = 2;

        public String name;
        public String syntax;
        public String text;
        public int mode;
        public String channel;
        private transient CommandAliasSyntaxParser syntaxParser;
        public boolean disableArgAutocomplete = false;

        public CommandAlias() {
        }

        public synchronized CommandAliasSyntaxParser getSyntaxParser() {
            if (syntaxParser != null && syntaxParser.getSyntax().equals(syntax))
                return syntaxParser;
            syntaxParser = null;
            if (syntax == null) return null;
            try {
                syntaxParser = new CommandAliasSyntaxParser(syntax);
            } catch (ParseException ignored) {
                // Invalid edits cannot fall back to a parser for the old syntax.
            }
            return syntaxParser;
        }

        public boolean checkSyntaxMatches(ServerConnectionData info, String[] args) {
            CommandAliasSyntaxParser parser = getSyntaxParser();
            if (parser == null || !parser.matches(info, args, 1))
                return false;
            if ("accept".equalsIgnoreCase(name)) {
                if (args.length < 2)
                    return false;
                for (int i = 1; i < args.length; i++) {
                    String target = args[i];
                    if (target == null || target.length() < 2 ||
                            (target.charAt(0) != '+' && target.charAt(0) != '-'))
                        return false;
                }
            }
            return true;
        }

        public static CommandAlias raw(String name, String syntax, String text) {
            CommandAlias ret = new CommandAlias();
            ret.name = name;
            ret.syntax = syntax;
            ret.text = text;
            ret.mode = MODE_RAW;
            return ret;
        }

        public static CommandAlias message(String name, String syntax, String channel, String message) {
            CommandAlias ret = new CommandAlias();
            ret.name = name;
            ret.syntax = syntax;
            ret.text = message;
            ret.channel = channel;
            ret.mode = MODE_MESSAGE;
            return ret;
        }
    }

    public static class ProcessCommandResult {
        public int mode;
        public String channel;
        public String text;

        public static ProcessCommandResult raw(String text) {
            ProcessCommandResult ret = new ProcessCommandResult();
            ret.mode = CommandAlias.MODE_RAW;
            ret.text = text;
            return ret;
        }

        public static ProcessCommandResult message(String channel, String text) {
            ProcessCommandResult ret = new ProcessCommandResult();
            ret.mode = CommandAlias.MODE_MESSAGE;
            ret.channel = channel;
            ret.text = text;
            return ret;
        }
    }
}
