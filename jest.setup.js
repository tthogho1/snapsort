/* eslint-env jest */
// Shared Jest setup.
// SafeAreaProvider renders nothing until native insets arrive; use the library's mock in tests.
jest.mock('react-native-safe-area-context', () =>
  require('react-native-safe-area-context/jest/mock').default,
);

// The camera preview is a native Fabric view: render a plain host element and record commands.
// Tests read `Commands.takePhoto` (a jest.fn) and fire `onCaptureResult` / `onCameraError` on it.
jest.mock('./src/specs/SnapCameraViewNativeComponent', () => {
  const React = require('react');
  const SnapCameraView = React.forwardRef((props, ref) =>
    React.createElement('SnapCameraView', { ...props, ref }),
  );
  return {
    __esModule: true,
    default: SnapCameraView,
    Commands: { takePhoto: jest.fn() },
  };
});
