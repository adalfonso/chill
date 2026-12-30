package com.adalfonso.chill.media;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CallerAllowlistTest {

  private static final String OWN = "com.adalfonso.chill";

  @Test
  public void android_auto_is_allowed() {
    assertTrue(CallerAllowlist.isAllowed(CallerAllowlist.ANDROID_AUTO, true, OWN));
  }

  @Test
  public void the_system_ui_and_framework_are_allowed() {
    assertTrue(CallerAllowlist.isAllowed(CallerAllowlist.SYSTEM_UI, true, OWN));
    assertTrue(CallerAllowlist.isAllowed(CallerAllowlist.ANDROID_FRAMEWORK, true, OWN));
  }

  @Test
  public void chill_itself_is_allowed() {
    assertTrue(CallerAllowlist.isAllowed(OWN, true, OWN));
  }

  @Test
  public void an_unlisted_package_is_rejected() {
    assertFalse(CallerAllowlist.isAllowed("com.example.snoop", true, OWN));
  }

  @Test
  public void a_lookalike_package_is_rejected() {
    assertFalse(CallerAllowlist.isAllowed("com.google.android.projection.gearhead.evil", true, OWN));
  }

  @Test
  public void an_allowed_name_android_cannot_confirm_is_rejected() {
    assertFalse(CallerAllowlist.isAllowed(CallerAllowlist.ANDROID_FRAMEWORK, false, OWN));
    assertFalse(CallerAllowlist.isAllowed(CallerAllowlist.ANDROID_AUTO, false, OWN));
    assertFalse(CallerAllowlist.isAllowed(OWN, false, OWN));
  }

  @Test
  public void a_missing_package_is_rejected() {
    assertFalse(CallerAllowlist.isAllowed(null, true, OWN));
  }
}
