package com.dowetechnologies.taximeter;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.pdf.PdfDocument;
import android.graphics.Paint;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.widget.*;
import android.view.*;
import org.json.*;
import java.io.*;
import java.text.DateFormat;
import java.util.*;

final class Shifts {
    private final MainActivity app;
    private final Meter meter;
    private final SharedPreferences prefs;
    private static final String ACTIVE = "activeShift";
    private static final String HISTORY = "shiftHistory";

    Shifts(MainActivity app) {
        this.app = app;
        meter = app.meter;
        prefs = meter.prefs;
    }

    boolean active() { return !prefs.getString(ACTIVE, "").isEmpty(); }
    JSONObject current() { return Meter.parse(prefs.getString(ACTIVE, "{}")); }

    void startScreen() {
        LinearLayout form = app.screen("Start shift", "shiftStart");
        app.add(form, app.text("Enter your driver and vehicle readings before opening the meter.", 15, MainActivity.MUTED, false), 12);
        EditText name = app.field(form, "Driver name", prefs.getString("lastDriverName", ""), android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        EditText odo = app.field(form, "Starting odometer reading", "", android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        app.add(form, app.button("START SHIFT", true, () -> {
            String driver = name.getText().toString().trim();
            String reading = odo.getText().toString().trim();
            if (driver.isEmpty()) { name.setError("Enter the driver's name"); return; }
            double value;
            try { value = Double.parseDouble(reading); if (!Double.isFinite(value) || value < 0) throw new NumberFormatException(); }
            catch (Exception e) { odo.setError("Enter a valid odometer reading"); return; }
            long now = System.currentTimeMillis();
            JSONObject shift = Meter.object("id", UUID.randomUUID().toString(), "driver", driver, "startOdometer", value,
                    "started", now, "trips", 0);
            prefs.edit().putString("lastDriverName", driver).putString(ACTIVE, shift.toString()).apply();
            meter.event("Shift started by " + driver);
            app.showMeter();
        }), 22);
    }

    void endShift() {
        if (!active()) { startScreen(); return; }
        if (meter.trip != null) { app.toast("Finish the active passenger fare before ending the shift."); return; }
        EditText odo = new EditText(app);
        odo.setSingleLine(true);
        odo.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        odo.setHint("Ending odometer reading");
        new AlertDialog.Builder(app).setTitle("End shift").setMessage("Enter the vehicle's ending odometer reading.")
                .setView(odo).setNegativeButton("Cancel", null).setPositiveButton("End shift", (d,w) -> {
                    double end;
                    try { end = Double.parseDouble(odo.getText().toString()); if (!Double.isFinite(end) || end < current().optDouble("startOdometer")) throw new NumberFormatException(); }
                    catch (Exception e) { app.toast("Ending odometer must be valid and no lower than the starting reading."); return; }
                    JSONObject shift = current();
                    long ended = System.currentTimeMillis();
                    double vehicleMiles = end - shift.optDouble("startOdometer");
                    long fare=0, extras=0, discounts=0, tax=0, tips=0, total=0;
                    double passengerMeters=0;
                    int trips=0;
                    JSONArray hires = meter.hires;
                    long started = shift.optLong("started");
                    for (int i=0;i<hires.length();i++) {
                        Meter.Trip trip = new Meter.Trip(hires.optJSONObject(i));
                        long tripStart=trip.data.optLong("started");
                        if (tripStart < started || tripStart > ended) continue;
                        trips++; fare += trip.fare(); extras += trip.extras(); discounts += trip.discount();
                        tax += trip.tax(); tips += trip.tip(); total += trip.total();
                        passengerMeters += trip.data.optDouble("meters",0);
                    }
                    double unitDivisor = meter.preset().optString("units","mi").equals("km") || meter.preset().optString("units","mi").equals("m") ? 1000d : 1609.344d;
                    double passengerDistance=passengerMeters/unitDivisor;
                    Meter.put(shift,"ended",ended); Meter.put(shift,"endOdometer",end); Meter.put(shift,"vehicleDistance",vehicleMiles);
                    Meter.put(shift,"passengerDistance",passengerDistance); Meter.put(shift,"nonPassengerDistance",Math.max(0,vehicleMiles-passengerDistance));
                    Meter.put(shift,"tripCount",trips); Meter.put(shift,"fare",fare); Meter.put(shift,"extras",extras);
                    Meter.put(shift,"discounts",discounts); Meter.put(shift,"tax",tax); Meter.put(shift,"tips",tips); Meter.put(shift,"total",total);
                    JSONArray history;
                    try { history = new JSONArray(prefs.getString(HISTORY, "[]")); }
                    catch (JSONException invalid) { history = new JSONArray(); }
                    history.put(shift);
                    prefs.edit().putString(HISTORY, history.toString()).remove(ACTIVE).apply();
                    meter.event("Shift ended by " + shift.optString("driver"));
                    summary(shift);
                }).show();
    }

    void summary(JSONObject s) {
        LinearLayout list=app.screen("Shift receipt","shiftReceipt");
        for(String line: Company.receiptLines(prefs)) app.add(list,app.text(line,15,MainActivity.WHITE,false),5);
        row(list,"Driver",s.optString("driver"));
        row(list,"Shift ID",s.optString("id"));
        row(list,"Started",date(s.optLong("started")));
        row(list,"Ended",date(s.optLong("ended")));
        row(list,"Duration",duration(s.optLong("ended")-s.optLong("started")));
        row(list,"Starting odometer",num(s.optDouble("startOdometer")));
        row(list,"Ending odometer",num(s.optDouble("endOdometer")));
        row(list,"Total vehicle mileage",num(s.optDouble("vehicleDistance")));
        row(list,"Passenger mileage",num(s.optDouble("passengerDistance")));
        row(list,"Non-passenger mileage",num(s.optDouble("nonPassengerDistance")));
        row(list,"Completed trips",Integer.toString(s.optInt("tripCount")));
        row(list,"Meter fares",cash(s.optLong("fare")));
        row(list,"Extras",cash(s.optLong("extras")));
        row(list,"Discounts","-"+cash(s.optLong("discounts")));
        row(list,"Tax collected",cash(s.optLong("tax")));
        row(list,"Tips",cash(s.optLong("tips")));
        row(list,"TOTAL COLLECTED",cash(s.optLong("total")));
        app.add(list,app.button("Save shift receipt",true,()->saveReceipt(s)),12);
        app.add(list,app.button("Start another shift",false,()->startScreen()),8);
    }
    private void row(LinearLayout l,String k,String v){ app.item(l,k,v,null); }
    private String cash(long cents){ return meter.preset().optString("currency","$")+Meter.digits(cents); }
    private String num(double n){ return String.format(Locale.US,"%.1f",n); }
    private String date(long n){ return DateFormat.getDateTimeInstance().format(new Date(n)); }
    private String duration(long ms){ long m=Math.max(0,ms/60000); return (m/60)+"h "+(m%60)+"m"; }

    private void saveReceipt(JSONObject s) {
        try {
            File f=new File(app.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS),"Taxi-Meter-Shift-"+s.optString("id")+".pdf");
            File dir=f.getParentFile(); if(dir!=null&&!dir.exists())dir.mkdirs();
            PdfDocument pdf=new PdfDocument(); Paint p=new Paint(Paint.ANTI_ALIAS_FLAG); p.setTextSize(12);
            PdfDocument.Page page=pdf.startPage(new PdfDocument.PageInfo.Builder(612,792,1).create());
            float y=48; page.getCanvas().drawText("TAXI METER - END OF SHIFT",36,y,p); y+=28;
            String[] rows={"Driver: "+s.optString("driver"),"Shift: "+s.optString("id"),"Started: "+date(s.optLong("started")),"Ended: "+date(s.optLong("ended")),
                    "Duration: "+duration(s.optLong("ended")-s.optLong("started")),"Starting odometer: "+num(s.optDouble("startOdometer")),
                    "Ending odometer: "+num(s.optDouble("endOdometer")),"Vehicle mileage: "+num(s.optDouble("vehicleDistance")),
                    "Passenger mileage: "+num(s.optDouble("passengerDistance")),"Non-passenger mileage: "+num(s.optDouble("nonPassengerDistance")),
                    "Completed trips: "+s.optInt("tripCount"),"Fares: "+cash(s.optLong("fare")),"Extras: "+cash(s.optLong("extras")),
                    "Discounts: -"+cash(s.optLong("discounts")),"Tax: "+cash(s.optLong("tax")),"Tips: "+cash(s.optLong("tips")),"TOTAL COLLECTED: "+cash(s.optLong("total"))};
            for(String r:rows){y+=22;page.getCanvas().drawText(r,36,y,p);}
            pdf.finishPage(page); try(FileOutputStream out=new FileOutputStream(f)){pdf.writeTo(out);} pdf.close();
            Intent view=new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f),"application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            app.startActivity(Intent.createChooser(view,"Open shift receipt"));
        } catch(Exception e){ app.toast("Could not save shift receipt: "+e.getMessage()); }
    }
}
