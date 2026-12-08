import type { ErrorOption, FieldError } from 'react-hook-form';

// 欄を持つ path だけが誤りに ref を残す、react-hook-form の useForm と同じ振る舞いの写す先。
// getValues は毎回同じ値の object を返すので、送信時の値を写し取らないと書き換えが送信時の値にも及ぶ
export const formWith = (...fields: string[]) => {
  const errors: Record<string, FieldError> = {};
  const values: Record<string, unknown> = Object.fromEntries(fields.map(name => [name, '']));
  return {
    errors,
    values,
    getValues: () => values,
    setError: (name: string, error: ErrorOption) => {
      errors[name] = {
        type: error.type ?? 'server',
        message: error.message,
        ref: fields.includes(name) ? { name } : undefined,
      };
    },
    getFieldState: (name: string) => ({ error: errors[name] }),
    clearErrors: (name: string) => {
      delete errors[name];
    },
  };
};

export const duplicate = (field: string) => ({
  response: {
    status: 409,
    data: {
      error: '同じ名前が既に登録されています',
      details: { [field]: '同じ名前が既に登録されています' },
    },
  },
});
