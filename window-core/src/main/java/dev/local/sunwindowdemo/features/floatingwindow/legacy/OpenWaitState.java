package dev.local.sunwindowdemo;

/** Waiting-request ownership, independent of Android views and scheduling. */
public final class OpenWaitState {
    public enum Change { KEEP, HIDE, SHOW }
    public record Request(String token,String pkg) {}
    private Request current;
    private String cancelledToken;

    public Change update(boolean hasWaiting,boolean waiting,boolean valid,boolean permitted,String token,String pkg){
        if(!hasWaiting)return Change.KEEP;
        if(!waiting||!valid){hide();return Change.HIDE;}
        if(!permitted)return Change.KEEP;
        if(token.equals(cancelledToken)||current!=null&&token.equals(current.token()))return Change.KEEP;
        current=new Request(token,pkg);return Change.SHOW;
    }
    public String packageName(){return current==null?null:current.pkg();}
    public void hide(){current=null;}
    public Request cancel(){
        Request request=current;
        if(request!=null)cancelledToken=request.token();
        hide();return request;
    }
    public boolean timeoutMatches(String token){return current!=null&&current.token().equals(token);}
}
