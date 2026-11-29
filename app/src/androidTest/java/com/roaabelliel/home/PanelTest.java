package com.roaabelliel.home;

import android.content.Intent;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

public class PanelTest extends InstrumentationTestCase {
  private HomeActivity activity;
  private Dashboard panel;
  private final ByteArrayOutputStream sent = new ByteArrayOutputStream();
  private final PipedOutputStream board = new PipedOutputStream();
  private Thread reader;

  private void launch() {
    Intent intent = new Intent(getInstrumentation().getTargetContext(), HomeActivity.class);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    activity = (HomeActivity) getInstrumentation().startActivitySync(intent);
    panel = activity.panel;
  }

  private void ui(Runnable action) {
    getInstrumentation().runOnMainSync(action);
  }

  private void await(String description, Callable<Boolean> check) throws Exception {
    long end = SystemClock.elapsedRealtime() + 30000;
    do {
      FutureTask<Boolean> result = new FutureTask<>(check);
      ui(result);
      if (result.get()) return;
      SystemClock.sleep(50);
    } while (SystemClock.elapsedRealtime() < end);
    fail(description);
  }

  private void attach() throws Exception {
    PipedInputStream input = new PipedInputStream(board);
    reader =
        new Thread(
            () -> {
              try {
                activity.readBoard(0, "Test board", input, sent);
              } catch (IOException e) {
                throw new AssertionError(e);
              }
            });
    reader.start();
    expectCommand("STATUS?");
    await("connected", () -> panel.refresh.isEnabled());
  }

  private void expectCommand(String command) throws Exception {
    long end = SystemClock.elapsedRealtime() + 10000;
    while (sent.size() == 0 && SystemClock.elapsedRealtime() < end) SystemClock.sleep(30);
    assertEquals(command + "\n", sent.toString("US-ASCII"));
    sent.reset();
  }

  private void reply(String line) throws Exception {
    board.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
  }

  private void textIs(TextView view, String expected) throws Exception {
    await(expected, () -> view.getText().toString().equals(expected));
  }

  @Override
  protected void tearDown() throws Exception {
    try {
      board.close();
      if (reader != null) reader.join(3000);
      if (activity != null) ui(activity::finish);
    } finally {
      super.tearDown();
    }
  }

  public void testControlsAndAlerts() throws Exception {
    launch();
    await("offline controls", () -> !panel.limit.isEnabled() && !panel.refresh.isEnabled());
    attach();
    reply("STATUS:LAMP:0,PLUG:1,DOOR:CLOSED,TEMP:24.5,ALARM:0");
    textIs(panel.temp, "24.5 °C");
    textIs(panel.door, "Closed");
    for (String key : new String[] {"LAMP", "PLUG"})
      for (int i : new int[] {1, 0}) {
        Button choice = panel.switches.get(key)[i];
        ui(choice::performClick);
        expectCommand(key + ":" + i);
        reply("ACK:" + key + ":" + i);
        textIs(
            panel.feedback,
            (key.equals("LAMP") ? "Lamp" : "Power plug") + (i == 1 ? " is on" : " is off"));
        await("confirmed", choice::isSelected);
      }
    ui(
        () -> {
          panel.limit.setText("30");
          panel.apply.performClick();
        });
    expectCommand("LIMIT:30");
    reply("ACK:LIMIT:30");
    reply("TEMP:31");
    await("threshold exceeded", () -> panel.alarm.getVisibility() == View.VISIBLE);
    reply("TEMP:30");
    await("at limit", () -> panel.alarm.getVisibility() == View.GONE);
    reply("ALARM:1");
    await("board alarm", () -> panel.alarm.getVisibility() == View.VISIBLE);
    reply("ALARM:0");
    await("board alarm cleared", () -> panel.alarm.getVisibility() == View.GONE);
    ui(panel.refresh::performClick);
    expectCommand("STATUS?");
    textIs(panel.feedback, "No confirmation. Refresh status.");
    ui(panel.link::performClick);
    textIs(panel.temp, "— °C");
    reply("TEMP:99");
    board.close();
    reader.join(3000);
    textIs(panel.temp, "— °C");
  }

  public void testPersistentHistory() throws Exception {
    launch();
    attach();
    reply("STATUS:DOOR:OPEN");
    reply("DOOR:CLOSED");
    reply("DOOR:OPEN");
    reply("TEMP:22.5");
    textIs(panel.temp, "22.5 °C");
    ui(activity::finish);
    getInstrumentation().waitForIdleSync();
    launch();
    ui(panel.historyButton::performClick);
    await(
        "newest events survive reopening",
        () ->
            ((TextView) panel.historyRows.getChildAt(0))
                    .getText()
                    .toString()
                    .startsWith("Opened · ")
                && ((TextView) panel.historyRows.getChildAt(1))
                    .getText()
                    .toString()
                    .startsWith("Closed · "));
  }

  public void testMalformedInputAndHistoryPages() throws Exception {
    launch();
    attach();
    ui(
        () -> {
          panel.limit.setText("");
          panel.apply.performClick();
        });
    await("invalid limit", () -> panel.limit.getError() != null);
    assertEquals(0, sent.size());
    ui(
        () -> {
          panel.limit.setText("-5");
          panel.apply.performClick();
        });
    expectCommand("LIMIT:-5");
    reply("ACK:LIMIT:-5");
    reply("TEMP:broken");
    char[] oversized = new char[1100];
    java.util.Arrays.fill(oversized, '9');
    reply("TEMP:" + new String(oversized));
    reply("DOOR:OPEN");
    textIs(panel.door, "Open");
    textIs(panel.temp, "— °C");
    for (int i = 0; i < 51; i++) reply(i % 2 == 0 ? "DOOR:CLOSED" : "DOOR:OPEN");
    reply("TEMP:-4");
    textIs(panel.temp, "-4 °C");
    ui(panel.historyButton::performClick);
    await(
        "page size",
        () ->
            panel.historyRows.getChildCount() == 50 && panel.older.getVisibility() == View.VISIBLE);
    ui(panel.older::performClick);
    await("older entries", () -> panel.historyRows.getChildCount() > 50);
  }
}
