package org.campusreader.reader;

/** Fault-injection checks for the actual refresh coordinator used by ReaderActivity. No network or account data. */
public final class RefreshLifecycleChecks {
    private static int checks;
    private static void check(boolean value,String label){checks++;if(!value)throw new AssertionError(label);}

    public static void main(String[] args) {
        DeferredPortalRefresh queue=new DeferredPortalRefresh();
        check(!queue.hasRequest(),"Fresh queue has no pending request");
        check(!queue.takeIfReady("account-A",false,true),"Empty queue does not fire");
        queue.request("account-A");queue.request("account-A");
        check(!queue.takeIfReady("account-A",true,true)&&queue.hasRequest(),"Login completion retained while request busy");
        check(!queue.takeIfReady("account-A",false,false)&&queue.hasRequest(),"Wait for SDK recovery without consuming request");
        check(queue.takeIfReady("account-A",false,true),"Run once after all prerequisites ready");
        check(!queue.takeIfReady("account-A",false,true)&&!queue.hasRequest(),"Duplicate completion requests coalesce");
        queue.request("account-A");check(!queue.takeIfReady("account-B",false,true)&&!queue.hasRequest(),"Discard old account's deferred request");
        queue.request("account-B");check(queue.takeIfReady("account-B",false,true),"New account can request its own refresh");
        System.out.println("Refresh lifecycle checks passed: "+checks);
    }
}
