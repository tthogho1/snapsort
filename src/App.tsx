/**
 * App root (detailed-design 2-1): navigation container with the bottom tabs.
 */
import { NavigationContainer } from '@react-navigation/native';
import { StatusBar } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';
import { LanguageProvider } from './i18n/LanguageProvider';
import { RootTabs } from './navigation/RootTabs';

function App() {
  return (
    <SafeAreaProvider>
      <StatusBar barStyle="dark-content" />
      <LanguageProvider>
        <NavigationContainer>
          <RootTabs />
        </NavigationContainer>
      </LanguageProvider>
    </SafeAreaProvider>
  );
}

export default App;
