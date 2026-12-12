package com.snapsort.testutil;

import android.app.Activity;
import android.content.Context;
import com.facebook.react.bridge.Callback;
import com.facebook.react.bridge.CatalystInstance;
import com.facebook.react.bridge.JavaScriptContextHolder;
import com.facebook.react.bridge.JavaScriptModule;
import com.facebook.react.bridge.NativeModule;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.RuntimeExecutor;
import com.facebook.react.bridge.UIManager;
import com.facebook.react.turbomodule.core.interfaces.CallInvokerHolder;
import com.facebook.react.uimanager.events.EventDispatcher;
import com.facebook.react.uimanager.events.EventDispatcherProvider;
import java.util.Collection;
import java.util.Collections;

/**
 * A ReactApplicationContext without a React instance, for hosting a real SnapCameraView in an
 * instrumented test (camera-capture-flow IT-CAM-041, IT-CAM-042).
 *
 * It has an Activity (the view binds CameraX to it) and an EventDispatcher that the test provides,
 * so the events the view sends to JS (onCaptureResult, onCameraError) can be recorded.
 * This is Java because EventDispatcherProvider is internal to React Native: Kotlin code outside
 * React Native cannot name it, but the interface is public in the bytecode.
 */
public class TestReactApplicationContext extends ReactApplicationContext implements EventDispatcherProvider {
  private final Activity activity;
  private final EventDispatcher dispatcher;

  public TestReactApplicationContext(Context context, Activity activity, EventDispatcher dispatcher) {
    super(context);
    this.activity = activity;
    this.dispatcher = dispatcher;
  }

  @Override
  public EventDispatcher getEventDispatcher() {
    return dispatcher;
  }

  @Override
  public Activity getCurrentActivity() {
    return activity;
  }

  @Override
  public boolean hasCurrentActivity() {
    return true;
  }

  @Override
  public <T extends JavaScriptModule> T getJSModule(Class<T> jsInterface) {
    throw new UnsupportedOperationException("no JS in this test context");
  }

  @Override
  public <T extends NativeModule> boolean hasNativeModule(Class<T> nativeModuleInterface) {
    return false;
  }

  @Override
  public Collection<NativeModule> getNativeModules() {
    return Collections.emptyList();
  }

  @Override
  public <T extends NativeModule> T getNativeModule(Class<T> nativeModuleInterface) {
    return null;
  }

  @Override
  public NativeModule getNativeModule(String moduleName) {
    return null;
  }

  @Override
  public CatalystInstance getCatalystInstance() {
    return null;
  }

  @Override
  public boolean hasActiveCatalystInstance() {
    return false;
  }

  @Override
  public boolean hasActiveReactInstance() {
    return false;
  }

  @Override
  public boolean hasCatalystInstance() {
    return false;
  }

  @Override
  public boolean hasReactInstance() {
    return false;
  }

  @Override
  public RuntimeExecutor getRuntimeExecutor() {
    return null;
  }

  @Override
  public void destroy() {}

  @Override
  public void handleException(Exception e) {
    throw new RuntimeException(e);
  }

  @Override
  public boolean isBridgeless() {
    return false;
  }

  @Override
  public JavaScriptContextHolder getJavaScriptContextHolder() {
    return null;
  }

  @Override
  public CallInvokerHolder getJSCallInvokerHolder() {
    return null;
  }

  @Override
  public UIManager getFabricUIManager() {
    return null;
  }

  @Override
  public String getSourceURL() {
    return null;
  }

  @Override
  public void registerSegment(int segmentId, String path, Callback callback) {}
}
