import { reactive } from 'vue';

export interface ConfirmOptions {
  title?: string;
  message: string;
  confirmLabel?: string;
  cancelLabel?: string;
  danger?: boolean;
}

export const confirmState = reactive<{
  open: boolean;
  title: string;
  message: string;
  confirmLabel: string;
  cancelLabel: string;
  danger: boolean;
  resolve: ((value: boolean) => void) | null;
}>({
  open: false,
  title: '',
  message: '',
  confirmLabel: '',
  cancelLabel: '',
  danger: true,
  resolve: null,
});

export function confirmDialog(input: string | ConfirmOptions): Promise<boolean> {
  if (confirmState.resolve) {
    confirmState.resolve(false);
    confirmState.resolve = null;
  }
  const opts: ConfirmOptions = typeof input === 'string' ? { message: input } : input;
  return new Promise<boolean>((resolve) => {
    confirmState.title = opts.title || '';
    confirmState.message = opts.message;
    confirmState.confirmLabel = opts.confirmLabel || '';
    confirmState.cancelLabel = opts.cancelLabel || '';
    confirmState.danger = opts.danger ?? true;
    confirmState.resolve = resolve;
    confirmState.open = true;
  });
}

export function settleConfirm(result: boolean) {
  const done = confirmState.resolve;
  confirmState.open = false;
  confirmState.resolve = null;
  if (done) done(result);
}
