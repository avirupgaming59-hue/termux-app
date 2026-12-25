package com.termux.terminal;

public class ApcTest extends TerminalTestCase {

    private static final String ESC = String.valueOf((char) 27);
    private static final String ST = ESC + String.valueOf((char) 92);
    private static final String ONE_PIXEL_PNG =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP4z8DwHwAFAAH/VscvDQAAAABJRU5ErkJggg==";

    public void testKittyPngValidatorChecksSignatureDimensionsAndCrc() {
        byte[] png = java.util.Base64.getDecoder().decode(ONE_PIXEL_PNG);
        assertTrue(TerminalEmulator.isValidKittyPng(png));
        png[png.length - 1] ^= 1;
        assertFalse(TerminalEmulator.isValidKittyPng(png));
        assertFalse(TerminalEmulator.isValidKittyPng(new byte[] {1, 2, 3}));
    }

    public void testKittyDirectPngHeaderPolicy() {
        assertTrue(TerminalEmulator.isDirectKittyPngHeader("a=T,f=100", "T"));
        assertTrue(TerminalEmulator.isDirectKittyPngHeader("i=2,a=T,f=100,t=d,m=0", "T"));
        assertFalse(TerminalEmulator.isDirectKittyPngHeader("a=T,f=24", "T"));
        assertFalse(TerminalEmulator.isDirectKittyPngHeader("a=T,f=100,t=s", "T"));
    }

    public void testKittyFeatureQueryReportsOnlyRequestedSupportedKeys() {
        withTerminalSized(12, 3)
            .enterString(ESC + "_Ga=q,i=31,e=T,f=100,c=5,r=3,C=1" + ST)
            .assertLinesAre("            ", "            ", "            ");
        assertEquals(ESC + "_Gi=31;e=T,f=100,c=5,r=3,C=1;OK" + ST,
            mOutput.getOutputAndClear());
    }

    public void testApcProbeRejectsUnsupportedPixelFormat() {
        withTerminalSized(2, 2)
            .enterString(ESC + "_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA" + ST)
            .assertLinesAre("  ", "  ");
        assertEquals(ESC + "_Gi=31;ENOTSUP: query supports only direct PNG (f=100)" + ST,
            mOutput.getOutputAndClear());
    }

    public void testOversizedApcIsDiscardedUntilTerminator() {
        StringBuilder input = new StringBuilder(ESC + "_G");
        for (int i = 0; i < 4700; i++) input.append('A');
        input.append(ST).append("safe");
        withTerminalSized(4, 2).enterString(input.toString()).assertLinesAre("safe", "    ");
    }
}
