package com.termux.terminal;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class KittyGraphicsRobolectricTest {

    private static final String ESC = String.valueOf((char) 27);
    private static final String ST = ESC + String.valueOf((char) 92);
    private static final String ONE_PIXEL_PNG =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP4z8DwHwAFAAH/VscvDQAAAABJRU5ErkJggg==";

    private TestOutput output;
    private TerminalEmulator terminal;

    @Before
    public void setUp() {
        output = new TestOutput();
        terminal = new TerminalEmulator(output, 12, 4, 13, 15, 8, null);
    }

    @Test
    public void chunkedPngCanBeTransmittedAndPlacedAgain() {
        String first = ONE_PIXEL_PNG.substring(0, 32);
        String second = ONE_PIXEL_PNG.substring(32, 64);
        String third = ONE_PIXEL_PNG.substring(64);

        enter(ESC + "_Ga=t,i=41,f=100,t=d,m=1;" + first + ST);
        enter(ESC + "_Gm=1;" + second + ST);
        enter(ESC + "_Gm=0;" + third + ST);
        assertEquals(ESC + "_Gi=41;OK" + ST, output.take());

        enter(ESC + "_Ga=d,d=I,i=41" + ST);
        assertEquals(ESC + "_Gi=41;OK" + ST, output.take());
        enter(ESC + "_Ga=p,i=41" + ST);
        assertEquals(ESC + "_Gi=41;ENOENT: image id was not found" + ST, output.take());
    }

    @Test
    public void quietOneSuppressesSuccessButKeepsErrors() {
        enter(ESC + "_Ga=t,i=42,f=100,q=1;" + ONE_PIXEL_PNG + ST);
        assertEquals("", output.take());

        enter(ESC + "_Ga=p,i=999,q=1" + ST);
        assertEquals(ESC + "_Gi=999;ENOENT: image id was not found" + ST, output.take());
    }

    @Test
    public void deleteByImageIdRemovesVisiblePlacement() {
        enter(ESC + "_Ga=t,i=43,f=100;" + ONE_PIXEL_PNG + ST);
        assertEquals(ESC + "_Gi=43;OK" + ST, output.take());
        enter(ESC + "_Ga=p,i=43" + ST);
        assertEquals(ESC + "_Gi=43;OK" + ST, output.take());
        assertEquals('+', terminal.getScreen().mLines[
            terminal.getScreen().externalToInternalRow(0)].mText[0]);

        enter(ESC + "_Ga=d,d=i,i=43" + ST);
        assertEquals(ESC + "_Gi=43;OK" + ST, output.take());
        assertEquals(' ', terminal.getScreen().mLines[
            terminal.getScreen().externalToInternalRow(0)].mText[0]);
    }

    private void enter(String sequence) {
        byte[] bytes = sequence.getBytes(StandardCharsets.UTF_8);
        terminal.append(bytes, bytes.length);
    }

    private static final class TestOutput extends TerminalOutput {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        @Override
        public void write(byte[] data, int offset, int count) {
            bytes.write(data, offset, count);
        }
        @Override public void titleChanged(String oldTitle, String newTitle) {}
        @Override public void onCopyTextToClipboard(String text) {}
        @Override public void onPasteTextFromClipboard() {}
        @Override public void onBell() {}
        @Override public void onColorsChanged() {}

        String take() {
            String result = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            bytes.reset();
            return result;
        }
    }
}
