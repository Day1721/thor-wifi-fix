package com.thor.wifi7mlofix;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

public class MultiLinkParserTest {
    private static class LinkRecord {
        final int linkId;
        final byte[] mac;
        LinkRecord(int linkId, byte[] mac) {
            this.linkId = linkId;
            this.mac = mac;
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("Assertion failed: " + msg);
    }

    public static void main(String[] args) {
        testZeroLengthNonPerStaSubelementDoesNotLoop();
        testMultiplePerStaSubelementsParsedCorrectly();
        testPerStaWithoutMacAddress();
        testMalformedAndTruncatedInputs();
        testFuzz10000RandomBuffers();
        System.out.println("ALL TESTS PASSED!");
    }

    private static void testZeroLengthNonPerStaSubelementDoesNotLoop() {
        // Subelement ID=1, Length=0 (exact stock Android 13 infinite loop trigger!),
        // followed by a valid Per-STA Profile (ID=0, Len=9: 2B STA Control + 7B STA Info w/ MAC)
        byte[] ie = new byte[] {
            // dummy header bytes before startOffset=2
            0x00, 0x00,
            // non-Per-STA subelement: id=1, len=0
            0x01, 0x00,
            // Per-STA subelement: id=0, len=9
            0x00, 0x09,
            // STA Control: linkId=2, MAC present (0x20) -> 0x22, 0x00
            0x22, 0x00,
            // STA Info: len=7, MAC=aa:bb:cc:dd:ee:ff
            0x07, (byte) 0xAA, (byte) 0xBB, (byte) 0xCC, (byte) 0xDD, (byte) 0xEE, (byte) 0xFF
        };

        List<LinkRecord> links = new ArrayList<>();
        MultiLinkParser.ParseResult res = MultiLinkParser.parseLinkInfoField(
                ie, 2, (id, mac) -> links.add(new LinkRecord(id, mac)));

        assertTrue(res.valid, "Expected valid parse");
        assertTrue(res.wouldHaveLooped, "Expected wouldHaveLooped=true");
        assertTrue(links.size() == 1, "Expected 1 link, got " + links.size());
        assertTrue(links.get(0).linkId == 2, "Expected linkId=2");
        assertTrue(Arrays.equals(links.get(0).mac,
                new byte[] {(byte) 0xAA, (byte) 0xBB, (byte) 0xCC, (byte) 0xDD, (byte) 0xEE, (byte) 0xFF}),
                "Expected matching MAC");
    }

    private static void testMultiplePerStaSubelementsParsedCorrectly() {
        // Two consecutive Per-STA profiles with extra STA Profile bytes.
        // Stock code forgot +2 and misaligned the second subelement!
        byte[] ie = new byte[] {
            // Per-STA #1: id=0, len=11 (2B ctrl + 7B staInfo + 2B extra profile bytes 0x00, 0x00)
            0x00, 0x0B,
            0x21, 0x00, // linkId=1, MAC present
            0x07, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66,
            0x00, 0x00, // trailing 0x00 bytes that stock code landed on!
            // Per-STA #2: id=0, len=9 (2B ctrl + 7B staInfo)
            0x00, 0x09,
            0x23, 0x00, // linkId=3, MAC present
            0x07, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06
        };

        List<LinkRecord> links = new ArrayList<>();
        MultiLinkParser.ParseResult res = MultiLinkParser.parseLinkInfoField(
                ie, 0, (id, mac) -> links.add(new LinkRecord(id, mac)));

        assertTrue(res.valid, "Expected valid parse for 2 links");
        assertTrue(links.size() == 2, "Expected 2 links, got " + links.size());
        assertTrue(links.get(0).linkId == 1, "Link 0 id=1");
        assertTrue(links.get(1).linkId == 3, "Link 1 id=3");
        assertTrue(Arrays.equals(links.get(1).mac, new byte[] {1, 2, 3, 4, 5, 6}), "Link 1 MAC");
    }

    private static void testPerStaWithoutMacAddress() {
        byte[] ie = new byte[] {
            0x00, 0x03, // id=0, len=3 (2B ctrl + 1B staInfoLen=1)
            0x05, 0x00, // linkId=5, MAC NOT present
            0x01        // staInfoLen=1
        };
        List<LinkRecord> links = new ArrayList<>();
        MultiLinkParser.ParseResult res = MultiLinkParser.parseLinkInfoField(
                ie, 0, (id, mac) -> links.add(new LinkRecord(id, mac)));

        assertTrue(res.valid, "Expected valid parse without MAC");
        assertTrue(links.size() == 1, "Expected 1 link");
        assertTrue(links.get(0).linkId == 5, "Expected linkId=5");
        assertTrue(links.get(0).mac == null, "Expected null MAC");
    }

    private static void testMalformedAndTruncatedInputs() {
        assertTrue(!MultiLinkParser.parseLinkInfoField(null, 0, null).valid, "null bytes");
        assertTrue(!MultiLinkParser.parseLinkInfoField(new byte[10], -1, null).valid, "negative offset");
        assertTrue(MultiLinkParser.parseLinkInfoField(new byte[0], 0, null).valid, "empty bytes");
        assertTrue(MultiLinkParser.parseLinkInfoField(new byte[] {0x00}, 0, null).valid, "1 trailing byte");
        // Subelement length overflows buffer
        assertTrue(!MultiLinkParser.parseLinkInfoField(new byte[] {0x01, 0x10, 0x00}, 0, null).valid, "overflow");
        // Per-STA with len=0
        assertTrue(!MultiLinkParser.parseLinkInfoField(new byte[] {0x00, 0x00, 0x00, 0x00, 0x00}, 0, null).valid, "per-sta len=0");
        // Per-STA with MAC bit set but staInfoLen=4 (<7)
        assertTrue(!MultiLinkParser.parseLinkInfoField(
                new byte[] {0x00, 0x06, 0x20, 0x00, 0x04, 1, 2, 3}, 0, null).valid, "short mac staInfo");
    }

    private static void testFuzz10000RandomBuffers() {
        Random rng = new Random(42L);
        for (int i = 0; i < 10000; i++) {
            int len = rng.nextInt(64);
            byte[] buf = new byte[len];
            rng.nextBytes(buf);
            // Bias some bytes to 0x00 to heavily stress zero-length subelement edge cases
            for (int j = 0; j < len; j++) {
                if (rng.nextInt(4) == 0) buf[j] = 0;
            }
            int offset = rng.nextInt(len + 2);
            MultiLinkParser.parseLinkInfoField(buf, offset, (id, mac) -> {});
        }
    }
}
