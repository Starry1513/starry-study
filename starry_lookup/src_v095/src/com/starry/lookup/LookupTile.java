package com.starry.lookup;

import android.content.Intent;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** 下拉快捷开关「取词」 */
public class LookupTile extends TileService {
  @Override public void onStartListening() { paint(); }
  @Override public void onTileAdded() { paint(); }
  @Override public void onClick() {
    LookupService s = LookupService.I;
    if (s == null) {   // 无障碍服务还没开：带去设置页
      startActivityAndCollapse(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      return;
    }
    s.setOn(!s.on);
    paint();
  }
  void paint() {
    Tile t = getQsTile(); if (t == null) return;
    LookupService s = LookupService.I;
    t.setLabel("取词");
    t.setState(s == null ? Tile.STATE_UNAVAILABLE : s.on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
    t.updateTile();
  }
}
