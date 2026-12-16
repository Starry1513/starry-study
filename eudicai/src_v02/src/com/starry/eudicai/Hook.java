package com.starry.eudicai;

import android.content.Context;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** 只作用于欧路主进程：MainApplication.onCreate 之后注册广播接收器 */
public class Hook implements IXposedHookLoadPackage {
  static final String PKG = "com.eusoft.eudic";

  @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
    if (!PKG.equals(lp.packageName) || !PKG.equals(lp.processName)) return;
    final ClassLoader cl = lp.classLoader;
    XposedHelpers.findAndHookMethod("com.eusoft.dict.MainApplication", cl, "onCreate", new XC_MethodHook() {
      @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
        try { Bridge.start((Context) p.thisObject, cl); }
        catch (Throwable t) { XposedBridge.log("StarryEudicAI start failed: " + t); }
      }
    });
  }
}
