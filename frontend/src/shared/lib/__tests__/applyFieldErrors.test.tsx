import { act, render, screen } from '@testing-library/react';
import { Controller, useForm, type UseFormReturn } from 'react-hook-form';
import { applyFieldErrors } from '@/shared/lib';

interface Values {
  name: string;
  nested: { code: string };
  hidden: string;
}

const rejected = (status: number, details?: Record<string, unknown>) => ({
  response: { status, data: { error: '要求を処理できません', ...(details && { details }) } },
});

// hidden は既定値だけを持ち、欄を描かない
const setup = () => {
  let form: UseFormReturn<Values> | null = null;
  const onValid = jest.fn();
  function Harness() {
    const current = useForm<Values>({
      defaultValues: { name: '', nested: { code: '' }, hidden: '' },
    });
    form = current;
    const { errors } = current.formState;
    return (
      <form onSubmit={event => void current.handleSubmit(onValid)(event)}>
        <label>
          名前
          <input {...current.register('name')} />
        </label>
        {errors.name && <p>{errors.name.message}</p>}
        <Controller
          control={current.control}
          name="nested.code"
          render={({ field, fieldState }) => (
            <>
              <label>
                コード
                <input {...field} />
              </label>
              {fieldState.error && <p>{fieldState.error.message}</p>}
            </>
          )}
        />
      </form>
    );
  }
  render(<Harness />);
  const apply = (error: unknown) => {
    let applied = false;
    act(() => {
      applied = applyFieldErrors(error, form!);
    });
    return applied;
  };
  return { form: () => form!, apply, onValid };
};

describe('applyFieldErrors', () => {
  it.each([400, 409])('%i の details が名指した欄に誤りを出し、その欄へフォーカスする', status => {
    const { form, apply } = setup();

    expect(apply(rejected(status, { name: '同じ名前が既に登録されています' }))).toBe(true);

    expect(screen.getByText('同じ名前が既に登録されています')).toBeVisible();
    expect(form().getFieldState('name').error).toMatchObject({
      type: 'server',
      message: '同じ名前が既に登録されています',
    });
    expect(screen.getByLabelText('名前')).toHaveFocus();
  });

  it('入れ子の項目名は同じ綴りの react-hook-form の path に出す', () => {
    const { apply } = setup();

    expect(apply(rejected(409, { 'nested.code': 'コードが重複しています' }))).toBe(true);

    expect(screen.getByText('コードが重複しています')).toBeVisible();
    expect(screen.getByLabelText('コード')).toHaveFocus();
  });

  it('欄の無い項目名は既定値があっても無視して false を返し、以後の送信を止めない', async () => {
    const { form, apply, onValid } = setup();

    expect(apply(rejected(409, { hidden: '重複', unknown: '重複' }))).toBe(false);

    expect(form().formState.errors).toEqual({});
    await act(async () => {
      await form().handleSubmit(onValid)();
    });
    expect(onValid).toHaveBeenCalledTimes(1);
  });

  it('欄の無い項目名と並ぶと、欄のある項目には出して先頭のその欄へフォーカスし、false を返す', () => {
    const { form, apply } = setup();

    expect(apply(rejected(409, { hidden: '重複', name: '名前が重複しています' }))).toBe(false);

    expect(form().getFieldState('hidden').error).toBeUndefined();
    expect(screen.getByText('名前が重複しています')).toBeVisible();
    expect(screen.getByLabelText('名前')).toHaveFocus();
  });

  it('欄の無い親の項目名は、先に出した子の欄の誤りを消さず、以後の送信も止めない', async () => {
    const { form, apply, onValid } = setup();

    expect(apply(rejected(409, { 'nested.code': 'コードが重複しています', nested: '重複' }))).toBe(
      false
    );

    expect(screen.getByText('コードが重複しています')).toBeVisible();
    expect(form().getFieldState('nested').error).not.toHaveProperty('message');
    await act(async () => {
      await form().handleSubmit(onValid)();
    });
    expect(onValid).toHaveBeenCalledTimes(1);
  });

  it('欄の無い親の項目名は、応答の前から子の欄にあった誤りも消さない', () => {
    const { form, apply } = setup();
    act(() => form().setError('nested.code', { type: 'validate', message: '入力の誤り' }));

    expect(apply(rejected(409, { nested: '重複' }))).toBe(false);

    expect(screen.getByText('入力の誤り')).toBeVisible();
  });

  it('文字列でない details の値は出せなかったものとし、他の欄に出せても false を返す', () => {
    const { apply } = setup();

    expect(apply(rejected(400, { name: '名前の誤り', 'nested.code': { reason: '誤り' } }))).toBe(
      false
    );

    expect(screen.getByText('名前の誤り')).toBeVisible();
  });

  it('複数の欄に出しても、フォーカスは先頭の欄に置く', () => {
    const { apply } = setup();

    expect(apply(rejected(400, { name: '名前の誤り', 'nested.code': 'コードの誤り' }))).toBe(true);

    expect(screen.getByText('名前の誤り')).toBeVisible();
    expect(screen.getByText('コードの誤り')).toBeVisible();
    expect(screen.getByLabelText('名前')).toHaveFocus();
  });

  it.each([404, 412, 422, 423, 500])('%i の details は欄に出さない', status => {
    const { form, apply } = setup();

    expect(apply(rejected(status, { name: '誤り' }))).toBe(false);

    expect(form().formState.errors).toEqual({});
  });

  it('details の無い応答や応答の無い失敗は欄に出さない', () => {
    const { form, apply } = setup();

    expect(apply(rejected(409))).toBe(false);
    expect(apply(new Error('network'))).toBe(false);
    expect(apply(rejected(400, { name: 1 }))).toBe(false);

    expect(form().formState.errors).toEqual({});
  });
});
