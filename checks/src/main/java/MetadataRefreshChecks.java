package org.campusreader.notices;

import org.campusreader.reader.NoticeRefreshPlan;
import java.util.*;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercises the actual fetch-routing branch with a network spy; no Android or account data. */
public final class MetadataRefreshChecks {
    private static int assertions;
    private static void check(boolean value,String label){assertions++;if(!value)throw new AssertionError(label);}
    public static void main(String[] args)throws Exception{
        NoticeKey key=NoticeKey.portalId("test:portal","101");
        CampusNotice old=new CampusNotice(key,"Old title",1,"","https://example.org/old",Collections.singletonList("https://example.org/p.png"),Collections.singletonList(new CampusNotice.Attachment("file","https://example.org/a.pdf","application/pdf")));
        CampusNotice summary=new CampusNotice(key,"Updated title",2,"","https://example.org/current",Collections.emptyList(),Collections.emptyList());
        CampusNotice fetchedOldDate=new CampusNotice(key,"Old title",1,"<p>old body</p>",old.originalUrl,old.imageUrls,old.attachments);
        CampusNotice fetched=new CampusNotice(key,summary.title,2,"<p>full body</p>",summary.originalUrl,old.imageUrls,old.attachments);
        AtomicInteger requests=new AtomicInteger();NoticeRefreshPlan.Fetcher network=()->{requests.incrementAndGet();return fetched;};

        // Evicted unprotected read notice remains metadata-only.
        CachedNotice evicted=new CachedNotice(old,true,false,1,false,Collections.emptyList());
        NoticeRefreshPlan.Content result=NoticeRefreshPlan.resolve(evicted,summary,network);
        check(result.metadataOnly,"Evicted unprotected read notice remains metadata-only");check(requests.get()==0,"No detail HTTP request for evicted read body");
        check(result.notice.bodyHtml.isEmpty(),"No body resurrection");check(result.notice.title.equals(summary.title)&&result.notice.publishedAtMillis==2,"List metadata updates title and date");
        check(result.notice.originalUrl.equals(summary.originalUrl),"Original URL updates from validated list");
        check(result.notice.imageUrls.equals(old.imageUrls)&&result.notice.attachments.equals(old.attachments),"Keep known image and attachment entries");
        check(evicted.read&&!evicted.later&&!evicted.bodyCached&&evicted.tags.isEmpty(),"Read/later/tag flags unchanged by plan");

        // Cached body with unchanged list date skips detail download (read, unread, later, tagged).
        CachedNotice cachedUnreadSameDate=new CachedNotice(fetched,false,false,1,true,Collections.emptyList());
        CachedNotice cachedReadSameDate=new CachedNotice(fetched,true,false,1,true,Collections.emptyList());
        CachedNotice cachedProtectedSameDate=new CachedNotice(fetched,true,true,1,true,Collections.singletonList(new NoticeTag(1,"keep")));
        NoticeRefreshPlan.Content skippedUnread=NoticeRefreshPlan.resolve(cachedUnreadSameDate,summary,network);
        check(skippedUnread.metadataOnly,"Cached unread notice with unchanged date skips detail fetch");
        check(NoticeRefreshPlan.resolve(cachedReadSameDate,summary,network).metadataOnly,"Cached read notice with unchanged date skips detail fetch");
        check(NoticeRefreshPlan.resolve(cachedProtectedSameDate,summary,network).metadataOnly,"Cached protected notice with unchanged date skips detail fetch");
        check(requests.get()==0,"Skipped unchanged cached notices issue zero detail HTTP requests");
        check(skippedUnread.notice.imageUrls.equals(old.imageUrls)&&skippedUnread.notice.attachments.equals(old.attachments),"Skipped cached notice keeps known resource metadata");
        NoticeRefreshPlan.resolve(cachedReadSameDate,summary,()->{throw new IOException("must not fetch");});
        check(true,"Unchanged cached notice succeeds without calling detail network");

        // Cached body with changed list date refetches detail.
        CachedNotice cachedReadOldDate=new CachedNotice(fetchedOldDate,true,false,1,true,Collections.emptyList());
        CachedNotice cachedUnreadOldDate=new CachedNotice(fetchedOldDate,false,false,1,true,Collections.emptyList());
        check(!NoticeRefreshPlan.resolve(cachedReadOldDate,summary,network).metadataOnly,"Cached read notice refetches when list date changes");
        check(!NoticeRefreshPlan.resolve(cachedUnreadOldDate,summary,network).metadataOnly,"Cached unread notice refetches when list date changes");
        check(requests.get()==2,"Date change triggers detail fetch once per changed notice");

        // Explicit force refresh refetches unchanged cached body, while keeping evicted unprotected read evicted.
        check(!NoticeRefreshPlan.resolve(cachedReadSameDate,summary,true,network).metadataOnly,"Force refresh refetches unchanged cached read body");
        check(!NoticeRefreshPlan.resolve(cachedUnreadSameDate,summary,true,network).metadataOnly,"Force refresh refetches unchanged cached unread body");
        check(NoticeRefreshPlan.resolve(evicted,summary,true,network).metadataOnly,"Force list refresh still does not resurrect evicted unprotected read body");
        check(requests.get()==4,"Force refresh invokes network only for non-evicted cached notices");

        // Uncached / first-seen / protected-evicted notices still download full body.
        check(!NoticeRefreshPlan.resolve(new CachedNotice(old,false,false,1,false,Collections.emptyList()),summary,network).metadataOnly,"Unread evicted body may download");
        check(!NoticeRefreshPlan.resolve(new CachedNotice(old,true,true,1,false,Collections.emptyList()),summary,network).metadataOnly,"Later read content may download");
        check(!NoticeRefreshPlan.resolve(new CachedNotice(old,true,false,1,false,Collections.singletonList(new NoticeTag(1,"keep"))),summary,network).metadataOnly,"Tagged read content may download");
        check(!NoticeRefreshPlan.resolve(null,summary,network).metadataOnly,"First-seen notice downloads full body");
        check(requests.get()==8,"Each eligible full refresh invokes network exactly once");

        NoticeRefreshPlan.resolve(evicted,summary,()->{throw new IOException("must not fetch");});check(true,"Metadata refresh remains available when detail network would fail");
        boolean rejected=false;try{CampusNotice mismatch=new CampusNotice(NoticeKey.portalId("test:portal","102"),"other",2,"",summary.originalUrl,Collections.emptyList(),Collections.emptyList());NoticeRefreshPlan.resolve(evicted,mismatch,network);}catch(IllegalArgumentException expected){rejected=true;}check(rejected,"Cannot reuse another notice's resource metadata");
        System.out.println("Metadata refresh checks passed: "+assertions);
    }
}
