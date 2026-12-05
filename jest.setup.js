/* eslint-env jest */
// Shared Jest setup.
// SafeAreaProvider renders nothing until native insets arrive; use the library's mock in tests.
jest.mock('react-native-safe-area-context', () =>
  require('react-native-safe-area-context/jest/mock').default,
);
