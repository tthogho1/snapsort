import Slider from '@react-native-community/slider';
import { StyleSheet, Text, View } from 'react-native';
import { THRESHOLD_MAX, THRESHOLD_MIN, THRESHOLD_STEP } from '../constants';
import { useI18n } from '../i18n/useI18n';
import { colors, space } from './theme';

type Props = {
  value: number;
  onChange: (value: number) => void;
  error?: string | null;
  disabled?: boolean;
};

/** Rounds to the 0.05 step: floating sums (0.1 + 0.05 × n) would otherwise drift. */
export const snapThreshold = (v: number) => Math.round(v / THRESHOLD_STEP) * THRESHOLD_STEP;

/** Confidence threshold 0.10–0.95 in 0.05 steps (F-09). */
export function ThresholdSlider({ value, onChange, error, disabled = false }: Props) {
  const { t } = useI18n();
  return (
    <View style={styles.field}>
      <View style={styles.row}>
        <Text style={styles.label}>{t.settings.threshold}</Text>
        <Text style={styles.value} testID="threshold-value">
          {value.toFixed(2)}
        </Text>
      </View>
      <Slider
        testID="threshold-slider"
        accessibilityLabel={t.settings.threshold}
        minimumValue={THRESHOLD_MIN}
        maximumValue={THRESHOLD_MAX}
        step={THRESHOLD_STEP}
        value={value}
        disabled={disabled}
        onValueChange={v => onChange(Number(snapThreshold(v).toFixed(2)))}
        minimumTrackTintColor={colors.primary}
        maximumTrackTintColor={colors.border}
        thumbTintColor={colors.primary}
      />
      <Text style={styles.hint}>{t.settings.thresholdHint}</Text>
      {error ? (
        <Text style={styles.error} testID="threshold-error">
          {error}
        </Text>
      ) : null}
    </View>
  );
}

const styles = StyleSheet.create({
  field: { gap: space.xs },
  row: { flexDirection: 'row', justifyContent: 'space-between' },
  label: { fontSize: 14, fontWeight: '600', color: colors.text },
  value: { fontSize: 15, fontWeight: '700', color: colors.text },
  hint: { fontSize: 12, color: colors.muted },
  error: { fontSize: 13, color: colors.error },
});
