/**
 * SCR-01 ホーム画面 (basic-design 2-3, detailed-design 7-2): start the batch, watch its
 * progress, cancel it, and see the last result.
 */
import { useNavigation } from '@react-navigation/native';
import { useState } from 'react';
import { ScrollView, StyleSheet, Text, View } from 'react-native';
import { Button } from '../components/Button';
import { LastRunSummary } from '../components/LastRunSummary';
import { ProgressPanel } from '../components/ProgressPanel';
import { SetupBanner } from '../components/SetupBanner';
import { Toast } from '../components/Toast';
import { colors, space } from '../components/theme';
import { useBatch } from '../hooks/useBatch';
import { useSettings } from '../hooks/useSettings';
import { useToast } from '../hooks/useToast';
import { useI18n } from '../i18n/useI18n';

export function HomeScreen() {
  const navigation = useNavigation<{
    navigate: (screen: 'Settings') => void;
  }>();
  const { settings, loadError, isComplete } = useSettings();
  const { status, isRunning, start, cancel } = useBatch();
  const [starting, setStarting] = useState(false);
  const [cancelRequested, setCancelRequested] = useState<string | null>(null);
  const { toast, showError, hide: hideToast } = useToast();

  const onStart = async () => {
    setStarting(true);
    try {
      await start();
    } catch (e) {
      showError(e);
    } finally {
      setStarting(false);
    }
  };

  const onCancel = async () => {
    setCancelRequested(status?.runId ?? null);
    try {
      await cancel();
    } catch (e) {
      setCancelRequested(null);
      showError(e);
    }
  };

  const loading = settings === null && loadError === null;
  const { t } = useI18n();

  return (
    <View style={styles.screen}>
      <ScrollView contentContainerStyle={styles.content} testID="home-screen">
        <View style={styles.folder}>
          <Text style={styles.label}>{t.home.targetFolder}</Text>
          <Text style={styles.folderName} testID="home-folder-name">
            {loading ? '…' : settings?.targetFolderName ?? t.common.notSet}
          </Text>
        </View>

        {!loading && !isComplete ? (
          <SetupBanner
            message={t.MSG_001}
            actionLabel={t.common.openSettings}
            onAction={() => navigation.navigate('Settings')}
            testID="setup-banner"
          />
        ) : null}

        <Button
          title={
            isRunning
              ? t.home.running
              : starting
              ? t.common.starting
              : t.home.start
          }
          disabled={loading || !isComplete || isRunning || starting}
          onPress={onStart}
          testID="start-button"
        />

        {isRunning && status ? (
          <ProgressPanel
            status={status}
            onCancel={onCancel}
            cancelling={cancelRequested === status.runId}
          />
        ) : status ? (
          <LastRunSummary status={status} />
        ) : null}
      </ScrollView>
      <Toast message={toast} onHide={hideToast} />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.background },
  content: {
    padding: space.l,
    gap: space.l,
    backgroundColor: colors.background,
    flexGrow: 1,
  },
  folder: { gap: space.xs },
  label: { fontSize: 13, color: colors.muted },
  folderName: { fontSize: 17, fontWeight: '600', color: colors.text },
});
