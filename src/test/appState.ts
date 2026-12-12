/**
 * The RN jest preset makes `AppState.currentState` a jest.fn, which jest.replaceProperty refuses.
 * Pin the value by redefining the property, and put the original descriptor back afterwards.
 */
import { AppState, type AppStateStatus } from 'react-native';

let original: PropertyDescriptor | undefined;

export function pinAppState(value: AppStateStatus) {
  if (!original) {
    original = Object.getOwnPropertyDescriptor(AppState, 'currentState');
  }
  Object.defineProperty(AppState, 'currentState', { value, configurable: true, writable: true });
}

/** Call from afterEach. */
export function restoreAppState() {
  if (original) {
    Object.defineProperty(AppState, 'currentState', original);
    original = undefined;
  }
}
