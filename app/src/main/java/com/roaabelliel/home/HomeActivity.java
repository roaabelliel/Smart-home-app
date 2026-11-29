package com.roaabelliel.home;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.*;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.*;
import android.provider.Settings;
import android.view.View;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class HomeActivity extends Activity {
  private static final UUID SERIAL = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
  private final ExecutorService writes = Executors.newSingleThreadExecutor();
  Dashboard panel;
  private SQLiteDatabase database;
  private Closeable activeLink;
  private OutputStream commands;
  private int generation;

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    database = openOrCreateDatabase("history.db", MODE_PRIVATE, null);
    database.execSQL(
        "CREATE TABLE IF NOT EXISTS door (id INTEGER PRIMARY KEY, time INTEGER, state TEXT)");
    panel = new Dashboard(this);
    setContentView(panel);
    panel.setOnApplyWindowInsetsListener(
        (v, i) -> {
          v.setPadding(
              i.getSystemWindowInsetLeft(),
              i.getSystemWindowInsetTop(),
              i.getSystemWindowInsetRight(),
              i.getSystemWindowInsetBottom());
          return i.consumeSystemWindowInsets();
        });
    panel.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    getWindow().setStatusBarColor(0xfffaf8f2);
  }

  private void emit(String kind, String value) {
    panel.connection(kind, value);
  }

  void chooseDevice() {
    if (Build.VERSION.SDK_INT >= 31
        && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, 1);
      return;
    }
    BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
    if (adapter == null) {
      emit("offline", "Bluetooth is unavailable on this device.");
      return;
    }
    if (!adapter.isEnabled()) {
      bluetoothSettings("Turn on Bluetooth to connect.");
      return;
    }
    ArrayList<BluetoothDevice> paired = new ArrayList<>(adapter.getBondedDevices());
    if (paired.isEmpty()) {
      bluetoothSettings("Pair your HC-05 in Bluetooth settings, then return here.");
      return;
    }
    String[] names = new String[paired.size()];
    for (int i = 0; i < paired.size(); i++)
      names[i] = paired.get(i).getName() + "\n" + paired.get(i).getAddress();
    new AlertDialog.Builder(this)
        .setTitle("Connect a paired device")
        .setItems(names, (dialog, i) -> connect(paired.get(i)))
        .setNeutralButton(
            "Pair device", (d, w) -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)))
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void bluetoothSettings(String message) {
    new AlertDialog.Builder(this)
        .setMessage(message)
        .setPositiveButton(
            "Settings", (d, w) -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)))
        .setNegativeButton("Cancel", null)
        .show();
  }

  @Override
  public void onRequestPermissionsResult(int id, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(id, permissions, results);
    if (id != 1) return;
    if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) chooseDevice();
    else emit("offline", "Allow Nearby devices in app settings to connect.");
  }

  private void closeLink() {
    generation++;
    commands = null;
    if (activeLink != null) {
      try {
        activeLink.close();
      } catch (IOException ignored) {
      }
      activeLink = null;
    }
  }

  private void connect(BluetoothDevice device) {
    closeLink();
    final int session = generation;
    final BluetoothSocket link;
    try {
      link = device.createRfcommSocketToServiceRecord(SERIAL);
    } catch (IOException | SecurityException e) {
      emit("offline", "Could not open Bluetooth.");
      return;
    }
    activeLink = link;
    String name = device.getName();
    emit("connecting", name);
    new Thread(
            () -> {
              try {
                link.connect();
                readBoard(session, name, link.getInputStream(), link.getOutputStream());
              } catch (IOException | SecurityException ignored) {
                // Closing a socket also interrupts a pending connect or read.
              } finally {
                failed(session);
              }
            },
            "hc05-reader")
        .start();
  }

  // Runs on the reader thread. Only the current connection can publish its output stream.
  void readBoard(int session, String name, InputStream source, OutputStream output)
      throws IOException {
    output.write("STATUS?\n".getBytes(StandardCharsets.US_ASCII));
    runOnUiThread(
        () -> {
          if (generation == session) {
            commands = output;
            emit("online", name);
          }
        });
    BufferedInputStream input = new BufferedInputStream(source);
    StringBuilder line = new StringBuilder();
    boolean oversized = false;
    int b;
    while ((b = input.read()) != -1) {
      if (b == '\n') {
        if (!oversized && line.length() > 0) deliver(session, line.toString().trim());
        line.setLength(0);
        oversized = false;
      } else if (line.length() < 1024) line.append((char) b);
      else oversized = true;
    }
  }

  private void deliver(int session, String line) {
    long timestamp = System.currentTimeMillis();
    runOnUiThread(
        () -> {
          if (generation != session) return;
          if (line.equals("DOOR:OPEN") || line.equals("DOOR:CLOSED"))
            database.execSQL(
                "INSERT INTO door(time,state) VALUES (?,?)",
                new Object[] {timestamp, line.substring(5)});
          panel.receive(line);
        });
  }

  private void failed(int session) {
    runOnUiThread(
        () -> {
          if (generation == session) {
            closeLink();
            emit("offline", "Connection lost. Check the board and reconnect.");
          }
        });
  }

  void disconnect() {
    closeLink();
    emit("offline", "Disconnected");
  }

  void send(String command) {
    OutputStream output = commands;
    int session = generation;
    if (output == null) return;
    writes.execute(
        () -> {
          try {
            output.write((command + "\n").getBytes(StandardCharsets.US_ASCII));
          } catch (IOException e) {
            failed(session);
          }
        });
  }

  Cursor history(int offset) {
    return database.rawQuery(
        "SELECT time,state FROM door ORDER BY id DESC LIMIT 51 OFFSET ?",
        new String[] {Integer.toString(offset)});
  }

  @Override
  public void onDestroy() {
    closeLink();
    panel.stopTimers();
    writes.shutdownNow();
    database.close();
    super.onDestroy();
  }
}
