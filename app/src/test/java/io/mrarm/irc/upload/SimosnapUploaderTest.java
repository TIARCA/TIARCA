package io.mrarm.irc.upload;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SimosnapUploaderTest {
    @Test
    public void acceptsOnlyJwtShapedTokens() {
        assertTrue(SimosnapUploader.isJwtFormat("eyJhbGciOiJIUzI1NiJ9.eyJhY2NvdW50IjoiYSJ9.Abc_123-"));
        for (String token : new String[] {
                null, "", "*", "anonymous", "header.payload", "header.payload.",
                "header.payload.signature.extra", "a.b. c", "a.b.c\\n", "a.b.c "
        }) {
            assertFalse("Accepted malformed token: " + token,
                    SimosnapUploader.isJwtFormat(token));
        }
    }

    @Test
    public void rejectsOversizedJwt() {
        String over = "a".repeat(8190) + ".b.c";
        assertFalse(SimosnapUploader.isJwtFormat(over));
    }

    @Test
    public void confirmationUsesTheSameNormalizedTargetForPrivateAndChannelRecipients() {
        assertEquals("Alice", SimosnapUploader.normalizeUploadTarget("Alice"));
        assertEquals("#media", SimosnapUploader.normalizeUploadTarget("#media"));
        assertEquals("Alice", SimosnapUploader.normalizeUploadTarget("  Alice  "));
        SimosnapUploader.ConfirmationDetails privateTarget =
                SimosnapUploader.confirmationDetails("Alice");
        SimosnapUploader.ConfirmationDetails channelTarget =
                SimosnapUploader.confirmationDetails("#media");
        assertEquals("Alice", privateTarget.targetNick);
        assertEquals("#media", channelTarget.targetNick);
        assertEquals(io.mrarm.irc.R.string.file_upload_confirm, privateTarget.messageResource);
        assertEquals(io.mrarm.irc.R.string.file_upload_confirm, channelTarget.messageResource);
        assertTrue(SimosnapUploader.hasUploadTarget("Alice"));
        assertTrue(SimosnapUploader.hasUploadTarget("#media"));
    }

    @Test
    public void missingOrBlankTargetUsesTheNoRecipientConfirmation() {
        assertNull(SimosnapUploader.normalizeUploadTarget(null));
        assertNull(SimosnapUploader.normalizeUploadTarget("  \t"));
        assertFalse(SimosnapUploader.hasUploadTarget(null));
        assertFalse(SimosnapUploader.hasUploadTarget("  "));
        SimosnapUploader.ConfirmationDetails absentTarget =
                SimosnapUploader.confirmationDetails(null);
        SimosnapUploader.ConfirmationDetails blankTarget =
                SimosnapUploader.confirmationDetails("  ");
        assertNull(absentTarget.targetNick);
        assertNull(blankTarget.targetNick);
        assertEquals(io.mrarm.irc.R.string.file_upload_insert_confirm,
                absentTarget.messageResource);
        assertEquals(io.mrarm.irc.R.string.file_upload_insert_confirm,
                blankTarget.messageResource);
    }

}
