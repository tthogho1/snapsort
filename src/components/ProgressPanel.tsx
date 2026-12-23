import { StyleSheet, Text, View } from 'react-native';
import { useI18n } from '../i18n/useI18n';
import type { BatchStatus } from '../types';
import { Button } from './Button';
import { colors, space } from './theme';

type Props = {
  status: BatchStatus;
  onCancel: () => void;
  cancelling: boolean;
};

/** Progress of the running batch (SCR-01): bar, counts and the cancel button (O-02). */
export function ProgressPanel({ status, onCancel, cancelling }: Props) {
  const { t } = useI18n();
  const ratio = status.total > 0 ? Math.min(1, status.processed / status.total) : 0;
  return (
    <View style={styles.panel} testID="progress-panel">
      <Text style={styles.title} testID="progress-text">
        {status.state === 'QUEUED' ? t.common.starting : t.progress(status.processed, status.total)}
      </Text>
      <View
        style={styles.track}
        accessibilityRole="progressbar"
        accessibilityValue={{ min: 0, max: status.total, now: status.processed }}>
        <View style={[styles.fill, { width: `${ratio * 100}%` }]} />
      </View>
      <View style={styles.counts}>
        <Count label={t.progressPanel.uploaded} value={status.uploaded} testID="count-uploaded" />
        <Count label={t.progressPanel.unknown} value={status.unknown} testID="count-unknown" />
        <Count label={t.progressPanel.failed} value={status.failed} testID="count-failed" />
      </View>
      <Button
        title={cancelling ? t.progressPanel.cancelling : t.progressPanel.cancel}
        variant="secondary"
        disabled={cancelling}
        onPress={onCancel}
        testID="cancel-button"
      />
    </View>
  );
}

function Count({ label, value, testID }: { label: string; value: number; testID: string }) {
  return (
    <View style={styles.count}>
      <Text style={styles.countValue} testID={testID}>
        {value}
      </Text>
      <Text style={styles.countLabel}>{label}</Text>
    </View>
  );
}

const styles = StyleSheet.create({
  panel: {
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: 8,
    padding: space.l,
    gap: space.m,
  },
  title: { fontSize: 16, fontWeight: '600', color: colors.text },
  track: { height: 8, borderRadius: 4, backgroundColor: colors.border, overflow: 'hidden' },
  fill: { height: 8, backgroundColor: colors.primary },
  counts: { flexDirection: 'row', justifyContent: 'space-around' },
  count: { alignItems: 'center' },
  countValue: { fontSize: 20, fontWeight: '700', color: colors.text },
  countLabel: { fontSize: 12, color: colors.muted },
});
