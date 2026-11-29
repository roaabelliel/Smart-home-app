package com.roaabelliel.home;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.text.DateFormat;
import java.util.*;

final class Dashboard extends ScrollView {
  private static final int PAPER = 0xfffaf8f2,
      INK = 0xff192e28,
      GREEN = 0xff244e42,
      PALE = 0xffe6eee8,
      WHITE = 0xffffffff,
      MUTED = 0xff50665e;
  final HomeActivity host;
  final TextView connection, pairHint, temp, door, alarm, feedback;
  final Button link, apply, refresh, historyButton, older;
  final EditText limit;
  final LinearLayout historyRows;
  final Map<String, Button[]> switches = new LinkedHashMap<>();
  private final Handler timer = new Handler();
  private final Runnable timeout = () -> noConfirmation();
  private final Runnable clearFeedback = () -> message("");
  private boolean online, connecting, boardAlarm, historyOpen;
  private Double temperature;
  private Integer threshold;
  private int historyCount;
  private String pending;

  Dashboard(HomeActivity host) {
    super(host);
    this.host = host;
    setFillViewport(true);
    setBackgroundColor(PAPER);
    LinearLayout body = column();
    body.setPadding(dp(18), dp(18), dp(18), dp(28));
    body.setFocusableInTouchMode(true);
    addView(body);

    LinearLayout header = row(body);
    weighted(header, text("Home Panel", 28, INK, true));
    link = button("Connect", GREEN, WHITE);
    header.addView(link);
    link.setOnClickListener(
        v -> {
          if (online || connecting) host.disconnect();
          else host.chooseDevice();
        });
    connection = text("", 15, MUTED, true);
    body.addView(connection);
    pairHint = text("Pair your HC-05 in Bluetooth settings, then tap Connect.", 15, MUTED, false);
    body.addView(pairHint);

    heading(body, "Appliances");
    LinearLayout devices = card(body, WHITE);
    for (String key : new String[] {"LAMP", "PLUG"}) {
      String name = key.equals("LAMP") ? "Lamp" : "Power plug";
      LinearLayout device = row(devices);
      weighted(device, text(name, 17, INK, true));
      Button[] choices = new Button[2];
      for (int i = 0; i < 2; i++) {
        String label = i == 0 ? "Off" : "On";
        String command = key + ":" + i;
        Button b = button(label, PALE, INK);
        b.setContentDescription(name + " " + label);
        b.setOnClickListener(v -> send(command));
        spaced(device, b);
        choices[i] = b;
      }
      switches.put(key, choices);
    }
    LinearLayout climate = card(body, GREEN);
    climate.addView(text("Room temperature", 17, WHITE, true));
    temp = text("— °C", 43, WHITE, true);
    climate.addView(temp);
    alarm = text("Temperature above limit", 16, 0xff472a00, true);
    alarm.setBackground(background(0xffffddaa));
    alarm.setPadding(dp(8), dp(6), dp(8), dp(6));
    alarm.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
    climate.addView(alarm);
    TextView limitLabel = text("Alert above (°C)", 15, WHITE, false);
    climate.addView(limitLabel);
    LinearLayout form = row(climate);
    limit = new EditText(host);
    limit.setId(View.generateViewId());
    limitLabel.setLabelFor(limit.getId());
    limit.setTextSize(18);
    limit.setSingleLine(true);
    limit.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
    limit.setTextColor(INK);
    limit.setHint("—");
    limit.setHintTextColor(MUTED);
    limit.setBackground(background(WHITE));
    limit.setPadding(dp(12), 0, dp(8), 0);
    limit.setMinHeight(dp(48));
    weighted(form, limit);
    apply = button("Set limit", 0xffd0e79c, INK);
    spaced(form, apply);
    apply.setOnClickListener(v -> setLimit());
    limit.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
    limit.setOnEditorActionListener(
        (v, action, event) -> {
          if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
          setLimit();
          return true;
        });

    heading(body, "Door");
    LinearLayout entry = card(body, WHITE);
    LinearLayout sensor = row(entry);
    weighted(sensor, text("Door sensor", 17, INK, true));
    door = text("Unknown", 16, MUTED, true);
    sensor.addView(door);
    historyButton = button("Show door history", PALE, INK);
    entry.addView(historyButton);
    historyRows = column();
    entry.addView(historyRows);
    older = button("Show older entries", PALE, INK);
    entry.addView(older);
    older.setOnClickListener(v -> loadHistory(false));
    historyButton.setOnClickListener(
        v -> {
          historyOpen = !historyOpen;
          historyButton.setText(historyOpen ? "Hide door history" : "Show door history");
          if (historyOpen) loadHistory(true);
          historyRows.setVisibility(historyOpen ? VISIBLE : GONE);
          if (!historyOpen) older.setVisibility(GONE);
        });
    older.setVisibility(GONE);
    refresh = button("Refresh status", GREEN, WHITE);
    below(body, refresh, 12);
    refresh.setOnClickListener(v -> send("STATUS?"));
    feedback = text("", 15, INK, true);
    feedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
    body.addView(feedback);
    connection("offline", "Disconnected");
  }

  void connection(String kind, String value) {
    online = kind.equals("online");
    connecting = kind.equals("connecting");
    connection.setText(
        online ? "Connected · " + value : connecting ? "Connecting to " + value + "…" : value);
    pairHint.setVisibility(!online && !connecting && "Disconnected".equals(value) ? VISIBLE : GONE);
    link.setText(online ? "Disconnect" : connecting ? "Cancel" : "Connect");
    for (Button[] group : switches.values())
      for (Button b : group) {
        b.setEnabled(online);
        if (!online) select(b, false);
      }
    for (View v : new View[] {limit, apply, refresh}) {
      v.setEnabled(online);
      v.setAlpha(online ? 1f : .62f);
    }
    if (!online) {
      stopTimers();
      pending = null;
      threshold = null;
      temperature = null;
      boardAlarm = false;
      alarm.setVisibility(GONE);
      temp.setText("— °C");
      door.setText("Unknown");
      limit.setText("");
      message("");
    }
  }

  private void setLimit() {
    int n;
    try {
      n = Integer.parseInt(limit.getText().toString().trim());
    } catch (NumberFormatException e) {
      limit.setError("Enter a whole number from −2147483648 to 2147483647");
      return;
    }
    ((InputMethodManager) host.getSystemService(Context.INPUT_METHOD_SERVICE))
        .hideSoftInputFromWindow(limit.getWindowToken(), 0);
    limit.clearFocus();
    send("LIMIT:" + n);
  }

  private void send(String command) {
    if (!online) return;
    stopTimers();
    pending = command;
    message("Waiting for board…");
    timer.postDelayed(timeout, 5000);
    host.send(command);
  }

  private void noConfirmation() {
    pending = null;
    message("No confirmation. Refresh status.");
  }

  private void message(String value) {
    feedback.setText(value);
    feedback.setVisibility(value.isEmpty() ? GONE : VISIBLE);
  }

  void stopTimers() {
    timer.removeCallbacksAndMessages(null);
  }

  void receive(String line) {
    boolean snapshot = line.startsWith("STATUS");
    String payload = line.replaceFirst("^ACK:", "").replaceFirst("^STATUS[: ]*", "");
    boolean recognized = false, relay = false;
    for (String field : payload.split("[,;\\s]+")) {
      String[] pair = field.split("[:=]", 2);
      if (pair.length == 2 && update(pair[0], pair[1])) {
        recognized = true;
        relay |= switches.containsKey(pair[0]);
      }
    }
    if (historyOpen && (line.equals("DOOR:OPEN") || line.equals("DOOR:CLOSED"))) loadHistory(true);
    if (recognized
        && (payload.equals(pending) || ("STATUS?".equals(pending) && (snapshot || relay)))) {
      stopTimers();
      String result = "Status updated";
      if (pending.startsWith("LIMIT:")) result = "Alert limit set to " + threshold + " °C";
      else if (!"STATUS?".equals(pending))
        result =
            (pending.startsWith("LAMP") ? "Lamp" : "Power plug")
                + (pending.endsWith("1") ? " is on" : " is off");
      pending = null;
      message(result);
      timer.postDelayed(clearFeedback, 3500);
    }
  }

  private boolean update(String key, String value) {
    if (switches.containsKey(key) && value.matches("[01]")) {
      Button[] group = switches.get(key);
      for (int i = 0; i < 2; i++) select(group[i], i == Integer.parseInt(value));
    } else if (key.equals("TEMP") && value.matches("-?\\d+(\\.\\d+)?")) {
      temperature = Double.parseDouble(value);
      temp.setText(value + " °C");
    } else if (key.equals("DOOR") && (value.equals("OPEN") || value.equals("CLOSED"))) {
      door.setText(value.equals("OPEN") ? "Open" : "Closed");
    } else if (key.equals("LIMIT")) {
      try {
        threshold = Integer.valueOf(value);
      } catch (NumberFormatException e) {
        return false;
      }
      limit.setText(value);
    } else if (key.equals("ALARM") && value.matches("[01]")) boardAlarm = value.equals("1");
    else return false;
    alarm.setVisibility(
        boardAlarm || (threshold != null && temperature != null && temperature > threshold)
            ? VISIBLE
            : GONE);
    return true;
  }

  private void select(Button button, boolean selected) {
    button.setSelected(selected);
    button.setBackground(background(selected ? GREEN : PALE));
    button.setTextColor(selected ? WHITE : INK);
    button.setAlpha(online ? 1f : .65f);
  }

  private void loadHistory(boolean reset) {
    if (reset) {
      historyCount = 0;
      historyRows.removeAllViews();
    }
    DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);
    try (Cursor rows = host.history(historyCount)) {
      int count = Math.min(50, rows.getCount());
      for (int i = 0; i < count && rows.moveToNext(); i++) {
        String event = rows.getString(1).equals("OPEN") ? "Opened" : "Closed";
        historyRows.addView(
            text(event + " · " + format.format(new Date(rows.getLong(0))), 15, INK, false));
      }
      historyCount += count;
      if (historyCount == 0)
        historyRows.addView(text("No door events recorded.", 15, MUTED, false));
      older.setVisibility(rows.getCount() > 50 ? VISIBLE : GONE);
    }
  }

  private int dp(int value) {
    return Math.round(getResources().getDisplayMetrics().density * value);
  }

  private GradientDrawable background(int color) {
    GradientDrawable shape = new GradientDrawable();
    shape.setColor(color);
    shape.setCornerRadius(dp(12));
    return shape;
  }

  private TextView text(String value, int size, int color, boolean bold) {
    TextView t = new TextView(host);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(color);
    if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
    t.setPadding(0, dp(4), 0, dp(4));
    return t;
  }

  private Button button(String label, int color, int ink) {
    Button b = new Button(host);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(16);
    b.setTextColor(ink);
    b.setMinWidth(dp(54));
    b.setMinimumWidth(dp(54));
    b.setMinHeight(dp(48));
    b.setMinimumHeight(dp(48));
    b.setPadding(dp(12), dp(6), dp(12), dp(6));
    b.setBackground(
        new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x337e9d88), background(color), null));
    return b;
  }

  private LinearLayout column() {
    LinearLayout l = new LinearLayout(host);
    l.setOrientation(LinearLayout.VERTICAL);
    return l;
  }

  private LinearLayout row(LinearLayout parent) {
    LinearLayout l = new LinearLayout(host);
    l.setGravity(Gravity.CENTER_VERTICAL);
    l.setPadding(0, dp(4), 0, dp(4));
    parent.addView(l);
    return l;
  }

  private void weighted(LinearLayout parent, View view) {
    parent.addView(view, new LinearLayout.LayoutParams(0, -2, 1));
  }

  private void spaced(LinearLayout parent, View view) {
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
    params.setMarginStart(dp(4));
    parent.addView(view, params);
  }

  private void below(LinearLayout parent, View view, int margin) {
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
    params.topMargin = dp(margin);
    parent.addView(view, params);
  }

  private void heading(LinearLayout parent, String title) {
    below(parent, text(title, 20, INK, true), 12);
  }

  private LinearLayout card(LinearLayout parent, int color) {
    LinearLayout card = column();
    card.setPadding(dp(14), dp(8), dp(14), dp(8));
    card.setBackground(background(color));
    below(parent, card, color == GREEN ? 12 : 2);
    return card;
  }
}
