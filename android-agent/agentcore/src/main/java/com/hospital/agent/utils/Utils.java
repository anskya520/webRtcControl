package com.hospital.agent.utils;

import android.Manifest;
import android.app.Service;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.text.TextUtils;

import androidx.core.app.ActivityCompat;

import java.lang.reflect.Method;

public class Utils {
    public static boolean isSunycare() {
        return android.os.Build.BRAND.equalsIgnoreCase("Sunycare");
    }
    private static String getSystemProperties(String prop, String def) {
        String str = null;
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Method get = c.getMethod("get", String.class);
            str = (String) get.invoke(c, prop);
        } catch (Exception e) {
            e.printStackTrace();
        }

        if (str.isEmpty()) {
            str = def;
        }

        return str;
    }
    public static String getPhoneIMEI(Context context) {
        return getSunyCareDeviceId(context);
        //return getIMEI(context);  //老的
    }
    private static String getSunyCareDeviceId(Context context) {
        if(isSunycare()) {
            String id =  getSystemProperties("sys.serialno", "");
            if(TextUtils.isEmpty(id)) {
                return getIMEI(context);
            } else {
                return id;
            }
        } else {
            return getIMEI(context);
        }
    }

    private static String getIMEI(Context context) {
        TelephonyManager tm = (TelephonyManager) context.getSystemService(Service.TELEPHONY_SERVICE);
        String imei = "";
        try {
            if (Build.VERSION.SDK_INT> Build.VERSION_CODES.P){
                imei = Settings.System.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
            } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
                if (ActivityCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                    imei = tm.getDeviceId();
                }
            } else {
                Method method = tm.getClass().getMethod("getImei");
                imei = (String) method.invoke(tm);
            }
            if (TextUtils.isEmpty(imei) || "0".equals(imei)){
                imei = Settings.Secure.getString(context.getApplicationContext().getContentResolver(), Settings.Secure.ANDROID_ID);
                if (TextUtils.isEmpty(imei)) {
                    imei = getWifiMac(context);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
            imei = Settings.Secure.getString(context.getApplicationContext().getContentResolver(), Settings.Secure.ANDROID_ID);
        }
        return imei;
    }

    /**
     * 获取wifimac
     * @param context
     */
    public static String getWifiMac(Context context){
        //wifi mac地址
        WifiManager wifi = (WifiManager)
                context.getSystemService(Context.WIFI_SERVICE);
        WifiInfo info = wifi.getConnectionInfo();
        return info.getMacAddress();
    }
}