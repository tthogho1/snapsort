import { useCallback, useState } from 'react';
import type { ToastMessage } from '../components/Toast';
import { useI18n } from '../i18n/useI18n';
import { codeOf, errorMessage } from '../messages';

let nextId = 0;

/** State for one screen's `<Toast>`: plain notices, and native rejections shown as their message. */
export function useToast() {
  const { t } = useI18n();
  const [toast, setToast] = useState<ToastMessage | null>(null);
  const notify = useCallback((text: string, kind: ToastMessage['kind'] = 'info') => {
    nextId += 1;
    setToast({ text, kind, id: nextId });
  }, []);
  const showError = useCallback((e: unknown) => notify(errorMessage(t, codeOf(e)), 'error'), [notify, t]);
  const hide = useCallback(() => setToast(null), []);
  return { toast, notify, showError, hide };
}
