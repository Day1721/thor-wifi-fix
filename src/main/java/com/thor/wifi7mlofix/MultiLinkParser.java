package com.thor.wifi7mlofix;

import java.util.Arrays;

/**
 * Fixed IEEE 802.11be Basic Multi-Link Element Link Info field parser.
 *
 * Fixes the AOSP Android 13 bug in
 * com.android.server.wifi.util.InformationElementUtil$MultiLink.parseLinkInfoField
 * where the 2-byte subelement TLV header (ID + Length) was omitted when advancing the
 * byte offset, causing an infinite loop on 0-length subelements or misaligned bytes.
 */
public final class MultiLinkParser {
    private static final int SUB_ELEMENT_HEADER_LEN = 2;
    private static final int PER_STA_SUB_ELEMENT_ID = 0;
    private static final int PER_STA_CONTROL_LEN = 2;
    private static final int PER_STA_LINK_ID_MASK = 0x0F;
    private static final int PER_STA_MAC_ADDRESS_PRESENT_MASK = 0x20;
    private static final int PER_STA_STA_INFO_LEN_MIN_WITH_MAC = 7; // 1 byte len + 6 bytes MAC

    public interface LinkConsumer {
        void onAffiliatedLink(int linkId, byte[] apMacBytesOrNull);
    }

    public static final class ParseResult {
        public final boolean valid;
        public final boolean wouldHaveLooped;

        public ParseResult(boolean valid, boolean wouldHaveLooped) {
            this.valid = valid;
            this.wouldHaveLooped = wouldHaveLooped;
        }
    }

    private MultiLinkParser() {}

    public static ParseResult parseLinkInfoField(byte[] bytes, int startOffset, LinkConsumer consumer) {
        if (bytes == null || startOffset < 0) {
            return new ParseResult(false, false);
        }

        int offset = startOffset;
        boolean wouldHaveLooped = false;

        // Every subelement has a 2-byte header: [1 byte ID][1 byte Length]
        while (offset + SUB_ELEMENT_HEADER_LEN <= bytes.length) {
            int subElementId = bytes[offset] & 0xFF;
            int subElementLen = bytes[offset + 1] & 0xFF;
            int nextOffset = offset + SUB_ELEMENT_HEADER_LEN + subElementLen;

            // Track cases that triggered the stock Android 13 infinite loop:
            // stock code advanced by `subElementLen` instead of `2 + subElementLen`.
            if (subElementLen == 0 && subElementId != PER_STA_SUB_ELEMENT_ID && offset + 5 <= bytes.length) {
                wouldHaveLooped = true;
            }

            if (nextOffset > bytes.length) {
                return new ParseResult(false, wouldHaveLooped);
            }

            if (subElementId != PER_STA_SUB_ELEMENT_ID) {
                offset = nextOffset;
                continue;
            }

            // Per-STA Profile payload must contain at least:
            // 2 bytes STA Control + 1 byte STA Info Length
            if (subElementLen < PER_STA_CONTROL_LEN + 1) {
                return new ParseResult(false, wouldHaveLooped);
            }

            int staControlOffset = offset + SUB_ELEMENT_HEADER_LEN;
            int staControlByte0 = bytes[staControlOffset] & 0xFF;
            int linkId = staControlByte0 & PER_STA_LINK_ID_MASK;

            int staInfoOffset = staControlOffset + PER_STA_CONTROL_LEN;
            int staInfoLen = bytes[staInfoOffset] & 0xFF;

            // STA Info Length includes the 1-byte length field itself.
            if (staInfoLen < 1 || subElementLen < PER_STA_CONTROL_LEN + staInfoLen) {
                return new ParseResult(false, wouldHaveLooped);
            }

            byte[] apMacBytes = null;
            if ((staControlByte0 & PER_STA_MAC_ADDRESS_PRESENT_MASK) != 0) {
                if (staInfoLen < PER_STA_STA_INFO_LEN_MIN_WITH_MAC) {
                    return new ParseResult(false, wouldHaveLooped);
                }
                int macStart = staInfoOffset + 1;
                apMacBytes = Arrays.copyOfRange(bytes, macStart, macStart + 6);
            }

            if (consumer != null) {
                consumer.onAffiliatedLink(linkId, apMacBytes);
            }

            // Always strictly advances by at least 2 + 3 = 5 bytes.
            offset = nextOffset;
        }

        return new ParseResult(true, wouldHaveLooped);
    }
}
