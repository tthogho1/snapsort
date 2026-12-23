import { StyleSheet, Text, View } from 'react-native';
import { useI18n } from '../i18n/useI18n';
import { runSummary } from '../messages';
import type { BatchStatus } from '../types';
import { colors, space } from './theme';

/** Result of the last finished run (SCR-01 last run): start time, outcome text. */
export function LastRunSummary({ status }: { status: BatchStatus }) {
  const { t } = useI18n();
  const lines = runSummary(t, status);
  if (lines.length === 0) {
    return null;
  }
  const failed = status.state === 'FAILED';
  return (
    <View style={[styles.box, failed && styles.failedBox]} testID="last-run">
      <Text style={styles.heading}>{t.lastRun.heading(formatTime(status.startedAt))}</Text>
      {lines.map(line => (
        <Text key={line} style={[styles.line, failed && styles.failedLine]}>
          {line}
        </Text>
      ))}
    </View>
  );
}

/** "2026-12-05T10:15:30.123+09:00" → "12/05 10:15" (the device's local time as sent). */
export function formatTime(iso: string): string {
  const m = /^\d{4}-(\d{2})-(\d{2})T(\d{2}):(\d{2})/.exec(iso);
  return m ? `${m[1]}/${m[2]} ${m[3]}:${m[4]}` : iso;
}

const styles = StyleSheet.create({
  box: {
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: 8,
    padding: space.l,
    gap: space.xs,
  },
  failedBox: { backgroundColor: colors.errorBg, borderColor: colors.error },
  heading: { fontSize: 13, color: colors.muted },
  line: { fontSize: 15, color: colors.text },
  failedLine: { color: colors.error },
});
