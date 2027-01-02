package io.mrarm.irc;

import io.mrarm.chatlib.dto.ChannelList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class ChannelListActivityTest {
    private final ChannelList.Entry z=new ChannelList.Entry("#Zulu",30,"");
    private final ChannelList.Entry a=new ChannelList.Entry("#alpha",10,"");
    private final ChannelList.Entry b=new ChannelList.Entry("#Beta",20,"");

    @Test public void filteringAndSortingNeverMutateTheSourceOrOlderPublishedList(){
        List<ChannelList.Entry> source=Arrays.asList(z,a,b);
        List<ChannelList.Entry> first=ChannelListActivity.filterAndSort(source,null,ChannelListActivity.SORT_NAME);
        assertEquals(Arrays.asList(a,b,z),first);
        assertEquals(Arrays.asList(z,b,a),ChannelListActivity.filterAndSort(source,"",ChannelListActivity.SORT_MEMBER_COUNT));
        assertEquals(Arrays.asList(a,b),ChannelListActivity.filterAndSort(source,"a",ChannelListActivity.SORT_NAME));
        assertEquals(Arrays.asList(z,a,b),source);
        assertEquals(Arrays.asList(a,b,z),first);
        assertNotSame(source,ChannelListActivity.filterAndSort(source,null,ChannelListActivity.SORT_UNSORTED));
    }

    @Test public void obsoleteQueryOrSortCannotBePublished(){
        int name=ChannelListActivity.SORT_NAME, count=ChannelListActivity.SORT_MEMBER_COUNT;
        assertTrue(ChannelListActivity.sameQuery(null,name,null,name));
        assertFalse(ChannelListActivity.sameQuery(null,name,"a",name));
        assertFalse(ChannelListActivity.sameQuery("a",name,null,name));
        assertFalse(ChannelListActivity.sameQuery("a",name,"ab",name));
        assertFalse(ChannelListActivity.sameQuery("a",name,"a",count));
    }
}
