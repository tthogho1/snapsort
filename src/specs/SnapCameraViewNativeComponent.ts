/**
 * Codegen spec for the native camera preview (basic-design 3-2, detailed-design 6-1). This file is
 * the source of truth for the view's props, events and commands.
 */
import type { CodegenTypes, HostComponent, ViewProps } from 'react-native';
import { codegenNativeCommands, codegenNativeComponent } from 'react-native';

/**
 * One capture's result. `fileName` is set when `ok`, `errorCode` when not. `trigger` is `manual`
 * (takePhoto) or `auto` (auto-capture, O-05); `label` is the target that fired an auto capture.
 */
export type CaptureResult = Readonly<{
  ok: boolean;
  fileName: string | null;
  errorCode: string | null;
  trigger: string;
  label: string | null;
}>;

export type CameraError = Readonly<{ code: string; message: string }>;

/** The camera became ready to take a photo (`true`) or stopped being ready (`false`). */
export type CameraReadyChange = Readonly<{ ready: boolean }>;

/**
 * Auto-capture state (O-05): `off`, `loading` (model loading), `watching` (waiting for a target),
 * `saving` (an auto capture is being saved), `waiting` (photographed; waiting for the target to
 * leave) or `error` (`errorCode` set).
 */
export type AutoCaptureStatus = Readonly<{ state: string; errorCode: string | null }>;

export interface NativeProps extends ViewProps {
  /** The camera runs (preview + capture) only while true. */
  active: boolean;
  /** Watch the preview and photograph targets (O-05). Runs only while `active` and labels are set. */
  autoCapture?: CodegenTypes.WithDefault<boolean, false>;
  /** Labels that trigger an auto capture (any one of them). */
  targetLabels?: ReadonlyArray<string>;
  /** Minimum score for a target to count: the settings screen's confidence threshold. */
  threshold?: CodegenTypes.WithDefault<CodegenTypes.Float, 0.5>;
  onCaptureResult?: CodegenTypes.DirectEventHandler<CaptureResult>;
  onCameraError?: CodegenTypes.DirectEventHandler<CameraError>;
  onCameraReadyChange?: CodegenTypes.DirectEventHandler<CameraReadyChange>;
  onAutoCaptureStatus?: CodegenTypes.DirectEventHandler<AutoCaptureStatus>;
}

type ComponentType = HostComponent<NativeProps>;

interface NativeCommands {
  takePhoto: (viewRef: React.ElementRef<ComponentType>) => void;
}

export const Commands: NativeCommands = codegenNativeCommands<NativeCommands>({
  supportedCommands: ['takePhoto'],
});

export default codegenNativeComponent<NativeProps>('SnapCameraView') as ComponentType;
