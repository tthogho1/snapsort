/**
 * Codegen spec for the native camera preview (basic-design 3-2, detailed-design 6-1). This file is
 * the source of truth for the view's props, events and commands.
 */
import type { CodegenTypes, HostComponent, ViewProps } from 'react-native';
import { codegenNativeCommands, codegenNativeComponent } from 'react-native';

/** One capture's result. `fileName` is set when `ok`, `errorCode` when not. */
export type CaptureResult = Readonly<{
  ok: boolean;
  fileName: string | null;
  errorCode: string | null;
}>;

export type CameraError = Readonly<{ code: string; message: string }>;

/** The camera became ready to take a photo (`true`) or stopped being ready (`false`). */
export type CameraReadyChange = Readonly<{ ready: boolean }>;

export interface NativeProps extends ViewProps {
  /** The camera runs (preview + capture) only while true. */
  active: boolean;
  onCaptureResult?: CodegenTypes.DirectEventHandler<CaptureResult>;
  onCameraError?: CodegenTypes.DirectEventHandler<CameraError>;
  onCameraReadyChange?: CodegenTypes.DirectEventHandler<CameraReadyChange>;
}

type ComponentType = HostComponent<NativeProps>;

interface NativeCommands {
  takePhoto: (viewRef: React.ElementRef<ComponentType>) => void;
}

export const Commands: NativeCommands = codegenNativeCommands<NativeCommands>({
  supportedCommands: ['takePhoto'],
});

export default codegenNativeComponent<NativeProps>('SnapCameraView') as ComponentType;
