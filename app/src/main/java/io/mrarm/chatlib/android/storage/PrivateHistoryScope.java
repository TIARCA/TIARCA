package io.mrarm.chatlib.android.storage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** Physical owner for a new PVT row and the currently authorized read view.
 * Related observations are projected, never merged or copied. */
public final class PrivateHistoryScope {
    public final String owner;
    public final List<String> visibleOwners;
    public final String viewToken;
    public final long colorId;
    public final boolean persistent;
    public PrivateHistoryScope(String owner, Collection<String> related) {
        this(owner,related,0);
    }
    public PrivateHistoryScope(String owner, Collection<String> related,long colorId) {
        this(owner,related,colorId,true);
    }
    public PrivateHistoryScope(String owner,Collection<String> related,long colorId,boolean persistent) {
        this.colorId=colorId;
        this.persistent=persistent;
        if (owner == null || owner.isEmpty()) throw new IllegalArgumentException("Missing private history owner");
        this.owner = owner;
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        keys.add(owner);
        if (related != null) keys.addAll(related);
        ArrayList<String> sorted=new ArrayList<>(keys);
        Collections.sort(sorted);
        visibleOwners = Collections.unmodifiableList(sorted);
        viewToken=String.join("|",sorted);
    }
    public PrivateHistoryScope(String owner) { this(owner, Collections.emptyList()); }
    public static PrivateHistoryScope volatileSession(String owner) {
        return new PrivateHistoryScope(owner,Collections.emptyList(),0,false);
    }
}
