import { act, render, screen } from '@testing-library/react';
import { Controller, useForm, type UseFormReturn } from 'react-hook-form';
import { applyFieldErrors, captureFieldValues, type FieldErrorPeers } from '@/shared/lib';

interface Values {
  name: string;
  nested: { code: string };
  tags: string[];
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
      defaultValues: { name: '', nested: { code: '' }, tags: ['a'], hidden: '' },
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
        <Controller
          control={current.control}
          name="tags"
          render={({ field, fieldState }) => (
            <>
              <label>
                タグ
                <input
                  ref={field.ref}
                  value={field.value.join(',')}
                  onChange={event => field.onChange(event.target.value.split(','))}
                />
              </label>
              {fieldState.error && <p>{fieldState.error.message}</p>}
            </>
          )}
        />
      </form>
    );
  }
  render(<Harness />);
  // 既定では送った値と今の値が同じ。送信後に書き換える試験は書き換える前に写し取った値を渡す
  const apply = (error: unknown, sent = captureFieldValues(form!), peers?: FieldErrorPeers) => {
    let applied = false;
    act(() => {
      applied = applyFieldErrors(error, form!, sent, peers);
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

  it('送った後に書き換えた欄には出さず false を返し、書き換えていない欄には出してフォーカスする', () => {
    const { form, apply } = setup();
    const sent = captureFieldValues(form());
    act(() => form().setValue('name', '別の名前'));

    expect(
      apply(rejected(409, { name: '名前が重複しています', 'nested.code': 'コードの誤り' }), sent)
    ).toBe(false);

    expect(form().getFieldState('name').error).toBeUndefined();
    expect(screen.queryByText('名前が重複しています')).not.toBeInTheDocument();
    expect(screen.getByText('コードの誤り')).toBeVisible();
    expect(screen.getByLabelText('コード')).toHaveFocus();
  });

  it('誤りを一緒に決める欄を送った後に書き換えていたら、誤りの付く欄が送った値のままでも出さない', () => {
    const { form, apply } = setup();
    const sent = captureFieldValues(form());
    act(() => form().setValue('nested.code', 'B'));

    expect(
      apply(rejected(409, { name: '組が重複しています' }), sent, { name: ['nested.code'] })
    ).toBe(false);

    expect(form().getFieldState('name').error).toBeUndefined();
  });

  it('誤りを一緒に決める欄が送った値のままなら出し、名指しの無い欄の書き換えは見ない', () => {
    const { form, apply } = setup();
    const sent = captureFieldValues(form());
    act(() => form().setValue('tags', ['a']));

    expect(
      apply(rejected(409, { name: '組が重複しています' }), sent, { name: ['nested.code'] })
    ).toBe(true);

    expect(screen.getByText('組が重複しています')).toBeVisible();
  });

  it('Object の既定の名前と同じ項目名は、欄が無いものとして無視する', () => {
    const { apply } = setup();

    expect(apply(rejected(409, { constructor: '誤り' }))).toBe(false);
  });

  it('送った後に書き換えた入れ子の欄にも出さない', () => {
    const { form, apply } = setup();
    const sent = captureFieldValues(form());
    act(() => form().setValue('nested.code', 'B'));

    expect(apply(rejected(409, { 'nested.code': 'コードが重複しています' }), sent)).toBe(false);

    expect(form().getFieldState('nested.code').error).toBeUndefined();
  });

  it('配列の値は中身で比べ、送った値のままなら出し、書き換えていれば出さない', () => {
    const { form, apply } = setup();
    const sent = captureFieldValues(form());
    act(() => form().setValue('tags', ['a']));

    expect(apply(rejected(400, { tags: 'タグの誤り' }), sent)).toBe(true);
    expect(screen.getByText('タグの誤り')).toBeVisible();

    act(() => form().clearErrors());
    act(() => form().setValue('tags', ['a', 'b']));
    expect(apply(rejected(400, { tags: 'タグの誤り' }), sent)).toBe(false);
    expect(form().getFieldState('tags').error).toBeUndefined();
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
