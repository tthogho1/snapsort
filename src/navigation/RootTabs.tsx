/** Bottom tabs Home / Camera / Settings (basic-design 2-1, detailed-design 7-1). Home is first. */
import { createBottomTabNavigator } from '@react-navigation/bottom-tabs';
import { StyleSheet, Text } from 'react-native';
import { colors } from '../components/theme';
import { useI18n } from '../i18n/useI18n';
import { CameraScreen } from '../screens/CameraScreen';
import { HomeScreen } from '../screens/HomeScreen';
import { SettingsScreen } from '../screens/SettingsScreen';

export type RootTabParamList = {
  Home: undefined;
  Camera: undefined;
  Settings: undefined;
};

const Tab = createBottomTabNavigator<RootTabParamList>();

const icon = (glyph: string) =>
  function TabIcon({ color }: { color: string }) {
    return <Text style={[styles.icon, { color }]}>{glyph}</Text>;
  };

export function RootTabs() {
  const { t } = useI18n();
  return (
    <Tab.Navigator
      initialRouteName="Home"
      screenOptions={{
        tabBarActiveTintColor: colors.primary,
        tabBarInactiveTintColor: colors.muted,
        headerTitleStyle: { fontWeight: '700' },
      }}>
      <Tab.Screen
        name="Home"
        component={HomeScreen}
        options={{ title: 'snapsort', tabBarLabel: t.tabs.home, tabBarIcon: icon('⌂'), tabBarButtonTestID: 'tab-home' }}
      />
      <Tab.Screen
        name="Camera"
        component={CameraScreen}
        options={{ title: t.tabs.camera, tabBarLabel: t.tabs.camera, tabBarIcon: icon('◉'), tabBarButtonTestID: 'tab-camera' }}
      />
      <Tab.Screen
        name="Settings"
        component={SettingsScreen}
        options={{ title: t.tabs.settings, tabBarLabel: t.tabs.settings, tabBarIcon: icon('⚙'), tabBarButtonTestID: 'tab-settings' }}
      />
    </Tab.Navigator>
  );
}

const styles = StyleSheet.create({ icon: { fontSize: 18 } });
