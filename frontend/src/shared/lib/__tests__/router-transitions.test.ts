import { leftSince, markTransitions, recordTransitionStart } from '../hooks/router-transitions';

// jsdom の location は http://localhost/ に留まる。遷移の開始だけを記録して比べる
describe('router-transitions', () => {
  it('遷移が始まっていなければ離れていない', () => {
    expect(leftSince(markTransitions())).toBe(false);
  });

  it('別のパスへの遷移が始まったら離れた', () => {
    const mark = markTransitions();
    recordTransitionStart('/elsewhere');
    expect(leftSince(mark)).toBe(true);
  });

  it('戻る・進むの絶対 URL もパスに解いて比べる', () => {
    const mark = markTransitions();
    recordTransitionStart('http://localhost/elsewhere?x=1');
    expect(leftSince(mark)).toBe(true);
  });

  it('クエリだけを変える遷移は離れた扱いにしない', () => {
    const mark = markTransitions();
    recordTransitionStart('/?status=open');
    expect(leftSince(mark)).toBe(false);
  });

  it('別のパスへ移って元のパスへ戻る遷移は離れた扱いにしない', () => {
    const mark = markTransitions();
    recordTransitionStart('/elsewhere');
    recordTransitionStart('http://localhost/');
    expect(leftSince(mark)).toBe(false);
  });
});
