package org.campusreader.notices;

import org.campusreader.config.Hashes;

/** Plain cached source only: no resource URL, cookie, or reading flags. */
public final class SummaryInput {
    public final String title, bodyText, contentHash;
    public final long cacheGeneration;
    public SummaryInput(String title,String bodyText){this(title,bodyText,0);}
    public SummaryInput(String title,String bodyText,long cacheGeneration){
        if(title==null||bodyText==null)throw new IllegalArgumentException("Missing source text");
        this.title=title;this.bodyText=bodyText;this.cacheGeneration=cacheGeneration;this.contentHash=hash(title+"\u0000"+bodyText);
    }
    public static String hash(String value){return Hashes.sha256Hex(value);}
}
