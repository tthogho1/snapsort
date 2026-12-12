/**
 * Small helpers shared by the integration tests that render the real <App />
 * (screen <-> hooks <-> mocked TurboModule).
 */
import { act, fireEvent, screen } from '@testing-library/react-native';
import { Platform } from 'react-native';

/** True when the Button with this testID is disabled. */
export const isDisabled = (testID: string) =>
  screen.getByTestId(testID).props.accessibilityState?.disabled === true;

export const press = (testID: string) => fireEvent.press(screen.getByTestId(testID));

/** Lets pending promise callbacks and effects run. */
export const settled = () => act(async () => {});

export async function goToTab(name: 'home' | 'camera' | 'settings') {
  await fireEvent.press(await screen.findByTestId(`tab-${name}`));
}

/** Fixes Platform.OS / Platform.Version (restored by jest.restoreAllMocks). */
export function setPlatform(os: 'android' | 'ios', version: number) {
  jest.replaceProperty(Platform, 'OS', os);
  jest.spyOn(Platform, 'Version', 'get').mockReturnValue(version as never);
}

/** Loosely typed view of a createNativeMock() function (to read arguments / set implementations). */
export const asMock = (fn: unknown) => fn as jest.Mock;
