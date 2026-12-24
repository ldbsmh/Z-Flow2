package io.relimus.zflow.contracts;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Thread-safe result observation, shared by Android adapters and fake backend tests. */
public final class OpenObservation implements OpenHandle {
    private static final Logger LOG=Logger.getLogger(OpenObservation.class.getName());
    private volatile OpenResult submission=OpenResult.UNKNOWN,result;
    private final List<Consumer<OpenResult>> observers=new ArrayList<>();
    private Runnable onDone=()->{};
    public OpenObservation() {}
    public OpenObservation(Runnable onDone){this.onDone=onDone==null?()->{}:onDone;}
    public void submitted(OpenResult value){submission=value;}
    public boolean complete(OpenResult value){
        java.util.Objects.requireNonNull(value,"result");
        List<Consumer<OpenResult>> callbacks;
        Runnable cleanup;
        synchronized(this){
            if(result!=null)return false;
            result=value;callbacks=new ArrayList<>(observers);observers.clear();cleanup=onDone;onDone=()->{};
        }
        // Cleanup failure must not escape complete()/close() (e.g. strand the
        // remaining handles in Engine.close) nor skip observer notification.
        try{cleanup.run();}
        catch(RuntimeException e){LOG.log(Level.WARNING,"OpenObservation cleanup failed",e);}
        for(Consumer<OpenResult> observer:callbacks)notify(observer,value);
        return true;
    }
    public static OpenObservation finished(OpenResult result){
        OpenObservation handle=new OpenObservation();handle.submitted(result);handle.complete(result);return handle;
    }
    @Override public OpenResult getSubmissionResult(){return submission;}
    @Override public OpenResult getResult(){return result;}
    @Override public boolean isDone(){return result!=null;}
    @Override public void whenComplete(Consumer<OpenResult> observer){
        if(observer==null)throw new NullPointerException("observer");
        OpenResult value;
        synchronized(this){value=result;if(value==null){observers.add(observer);return;}}
        notify(observer,value);
    }
    @Override public void close(){complete(OpenResult.CANCELLED);}
    private static void notify(Consumer<OpenResult> observer,OpenResult result){
        try{observer.accept(result);}catch(RuntimeException ignored){/* One observer cannot strand the remaining waiters. */}
    }
}
