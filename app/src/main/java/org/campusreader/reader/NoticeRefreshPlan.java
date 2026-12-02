package org.campusreader.reader;

import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.CampusNotice;
import org.campusreader.portal.CampusPortalParser;
import java.io.IOException;

/** Skips redundant detail downloads for evicted read bodies and unchanged cached notices unless forced. */
public final class NoticeRefreshPlan {
    public interface Fetcher {CampusNotice fetch()throws IOException,CampusPortalParser.ParseException;}
    public static final class Content {
        public final CampusNotice notice;
        public final boolean metadataOnly;
        Content(CampusNotice notice,boolean metadataOnly){this.notice=notice;this.metadataOnly=metadataOnly;}
    }
    private NoticeRefreshPlan(){}
    public static Content resolve(CachedNotice existing,CampusNotice summary,Fetcher fetcher)throws IOException,CampusPortalParser.ParseException{
        return resolve(existing,summary,false,fetcher);
    }
    public static Content resolve(CachedNotice existing,CampusNotice summary,boolean forceBodyRefresh,Fetcher fetcher)throws IOException,CampusPortalParser.ParseException{
        if(summary==null)throw new IllegalArgumentException("Missing summary");
        if(existing!=null&&!existing.content.key.equals(summary.key))throw new IllegalArgumentException("Notice identity changed");
        if(existing!=null){
            boolean evictedUnprotectedRead=existing.read&&!existing.bodyCached&&!existing.later&&existing.tags.isEmpty();
            boolean unchangedCachedBody=!forceBodyRefresh&&existing.bodyCached
                    &&existing.content.publishedAtMillis==summary.publishedAtMillis;
            if(evictedUnprotectedRead||unchangedCachedBody){
                CampusNotice metadata=new CampusNotice(summary.key,summary.title,summary.publishedAtMillis,"",summary.originalUrl,
                        existing.content.imageUrls,existing.content.attachments);
                return new Content(metadata,true);
            }
        }
        if(fetcher==null)throw new IllegalArgumentException("Missing fetcher");
        return new Content(fetcher.fetch(),false);
    }
}
