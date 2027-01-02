package io.mrarm.chatlib.irc;

import java.util.*;

public abstract class RequestResponseCommandHandler<RequestIdentifier, ResponseType> implements CommandDisconnectHandler,
        ErrorCommandHandler.ErrorCallback {

    private final ErrorCommandHandler errorCommandHandler;
    private final Map<RequestIdentifier, Queue<CallbackData<RequestIdentifier, ResponseType>>> callbacks = new HashMap<>();
    private final int[] handledErrors;
    private final boolean sharedResponseMode;

    public RequestResponseCommandHandler(ErrorCommandHandler handler, boolean sharedResponseMode) {
        errorCommandHandler = handler;
        handledErrors = getHandledErrors();
        this.sharedResponseMode = sharedResponseMode;
    }

    public abstract int[] getHandledErrors();

    public boolean onRequested(RequestIdentifier i, Callback<ResponseType> callback, ErrorCallback<RequestIdentifier> errorCallback) {
        synchronized (callbacks) {
            Queue<CallbackData<RequestIdentifier,ResponseType>> pending=callbacks.computeIfAbsent(i,key->new ArrayDeque<>());
            boolean send=!sharedResponseMode||pending.isEmpty();
            pending.add(new CallbackData<>(callback,errorCallback));
            if(send)errorCommandHandler.addErrorCallback(handledErrors,this);
            return send;
        }
    }

    /** Remove one request or a shared group before delivering any callback. */
    private Collection<CallbackData<RequestIdentifier,ResponseType>> take(RequestIdentifier id,int consumedError){
        synchronized(callbacks){
            Queue<CallbackData<RequestIdentifier,ResponseType>> pending=callbacks.get(id);
            if(pending==null)return Collections.emptyList();
            for(int code:handledErrors)if(code!=consumedError)errorCommandHandler.cancelErrorCallback(code,this);
            if(sharedResponseMode){
                callbacks.remove(id);
                return pending;
            }
            CallbackData<RequestIdentifier,ResponseType> first=pending.remove();
            if(pending.isEmpty())callbacks.remove(id);
            return Collections.singletonList(first);
        }
    }

    protected boolean onError(RequestIdentifier id,int commandId,String error,boolean unqueue){
        Collection<CallbackData<RequestIdentifier,ResponseType>> pending=take(id,unqueue?-1:commandId);
        for(CallbackData<RequestIdentifier,ResponseType> item:pending)
            if(item.errorCallback!=null)item.errorCallback.onError(id,commandId,error);
        return !pending.isEmpty();
    }

    protected void onResponse(RequestIdentifier id,ResponseType response){
        for(CallbackData<RequestIdentifier,ResponseType> item:take(id,-1))
            if(item.callback!=null)item.callback.onResponse(response);
    }

    protected void onCancelled(RequestIdentifier id){take(id,-1);}

    @Override public void onDisconnected(){
        Map<RequestIdentifier,Queue<CallbackData<RequestIdentifier,ResponseType>>> abandoned;
        synchronized(callbacks){
            abandoned=new HashMap<>(callbacks);
            callbacks.clear();
            for(Queue<CallbackData<RequestIdentifier,ResponseType>> pending:abandoned.values())
                for(int n=sharedResponseMode?1:pending.size();n>0;n--)
                    errorCommandHandler.cancelErrorCallback(handledErrors,this);
        }
        for(Map.Entry<RequestIdentifier,Queue<CallbackData<RequestIdentifier,ResponseType>>> entry:abandoned.entrySet())
            for(CallbackData<RequestIdentifier,ResponseType> item:entry.getValue())
                if(item.errorCallback!=null){
                    try{item.errorCallback.onError(entry.getKey(),-1,"Disconnected from server");}
                    catch(RuntimeException failure){failure.printStackTrace();}
                }
    }

    public boolean hasRequest(RequestIdentifier i) {
        synchronized (callbacks) {
            return callbacks.containsKey(i);
        }
    }

    public void reset() {
        synchronized (callbacks) {
            callbacks.clear();
        }
    }

    public interface Callback<ResponseType> {

        void onResponse(ResponseType type);

    }

    public interface ErrorCallback<RequestIdentifier> {

        void onError(RequestIdentifier i, int errorCommandId, String errorMessage);

    }

    private static class CallbackData<RequestIdentifier, ResponseType> {
        Callback<ResponseType> callback;
        ErrorCallback<RequestIdentifier> errorCallback;

        CallbackData(Callback<ResponseType> cb, ErrorCallback<RequestIdentifier> e) {
            this.callback = cb;
            this.errorCallback = e;
        }
    }

}
