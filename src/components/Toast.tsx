import { useEffect } from 'react';
import { StyleSheet, Text, View } from 'react-native';
import { colors, space } from './theme';

export type ToastMessage = { text: string; kind: 'info' | 'error'; id: number };

type Props = {
  message: ToastMessage | null;
  onHide: () => void;
  durationMs?: number;
};

/**
 * A short notice that disappears by itself (detailed-design 3-2: toast or inline). It floats at the
 * bottom of its parent, so render it outside any ScrollView: inside one it scrolls out of sight.
 */
export function Toast({ message, onHide, durationMs = 3000 }: Props) {
  useEffect(() => {
    if (!message) {
      return;
    }
    const t = setTimeout(onHide, durationMs);
    return () => clearTimeout(t);
  }, [message, onHide, durationMs]);

  if (!message) {
    return null;
  }
  const error = message.kind === 'error';
  return (
    <View
      style={[styles.toast, error ? styles.error : styles.info]}
      accessibilityLiveRegion="polite"
      testID="toast"
    >
      <Text style={[styles.text, error && styles.errorText]}>
        {message.text}
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  toast: {
    position: 'absolute',
    left: space.l,
    right: space.l,
    bottom: space.l,
    borderRadius: 8,
    padding: space.m,
    borderWidth: 1,
    elevation: 4,
  },
  info: { backgroundColor: colors.successBg, borderColor: colors.success },
  error: { backgroundColor: colors.errorBg, borderColor: colors.error },
  text: { fontSize: 15, color: colors.text },
  errorText: { color: colors.error },
});
