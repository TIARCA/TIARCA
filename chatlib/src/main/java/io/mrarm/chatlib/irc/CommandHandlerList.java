package io.mrarm.chatlib.irc;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.mrarm.chatlib.irc.handlers.*;

public class CommandHandlerList {

    private final Map<String, CommandHandler> handlers = new HashMap<>();
    private final ErrorCommandHandler errorCommandHandler = new ErrorCommandHandler();

    // Shared stateless handlers are published once by class initialization.
    private static class Defaults {
        static final CommandHandlerList LIST = create();

        private static CommandHandlerList create() {
            CommandHandlerList list = new CommandHandlerList();
            list.registerHandler(new JoinCommandHandler());
            list.registerHandler(new PartCommandHandler());
            list.registerHandler(new QuitCommandHandler());
            list.registerHandler(new ModeCommandHandler());
            list.registerHandler(new WelcomeCommandHandler());
            list.registerHandler(new ISupportCommandHandler());
            list.registerHandler(new PingCommandHandler());
            list.registerHandler(new AwayCommandHandler());
            list.registerHandler(new TopicCommandHandler());
            list.registerHandler(new TopicWhoTimeCommandHandler());
            list.registerHandler(new KickCommandHandler());
            return list;
        }
    }

    public synchronized void addDefaultHandlers() {
        handlers.putAll(Defaults.LIST.handlers);
        registerHandler(new MessageCommandHandler());
        registerHandler(new PongCommandHandler(errorCommandHandler));
        registerHandler(new NickCommandHandler(errorCommandHandler));
        registerHandler(new WhoisCommandHandler(errorCommandHandler));
        registerHandler(new NamesReplyCommandHandler());
        registerHandler(new MotdCommandHandler());
        registerHandler(new CapCommandHandler());
        registerHandler(new ListCommandHandler());
    }

    CommandHandler findHandler(String command) {
        CommandHandler handler;
        synchronized (this) {
            handler = handlers.get(command);
        }
        return handler != null ? handler :
                errorCommandHandler.canHandle(command) ? errorCommandHandler : null;
    }

    public CommandHandler getHandlerFor(String command) throws InvalidMessageException {
        CommandHandler handler = findHandler(command);
        if (handler == null)
            throw new InvalidMessageException("No such command found (" + command + ")");
        return handler;
    }

    public synchronized void registerHandler(CommandHandler handler) {
        Map<String, CommandHandler> additions = new HashMap<>();
        for (Object command : handler.getHandledCommands()) {
            String key = command instanceof Integer ?
                    String.format(Locale.ROOT, "%03d", command) : command.toString();
            if (handlers.containsKey(key) || additions.put(key, handler) != null)
                throw new IllegalStateException("Handler registration name collision");
        }
        handlers.putAll(additions);
    }

    public synchronized void unregisterHandler(CommandHandler handler) {
        handlers.values().removeIf(value -> value == handler);
    }

    public synchronized <T> T getHandler(Class<? extends T> cl) {
        for (CommandHandler handler : handlers.values())
            if (handler.getClass().equals(cl)) return cl.cast(handler);
        return null;
    }

    public ErrorCommandHandler getErrorCommandHandler() {
        return errorCommandHandler;
    }

    public void notifyDisconnected() {
        Set<CommandHandler> snapshot;
        synchronized (this) {
            snapshot = new LinkedHashSet<>(handlers.values());
        }
        for (CommandHandler handler : snapshot) {
            if (handler instanceof CommandDisconnectHandler) {
                try { ((CommandDisconnectHandler) handler).onDisconnected(); }
                catch (RuntimeException failure) { failure.printStackTrace(); }
            }
        }
    }
}
