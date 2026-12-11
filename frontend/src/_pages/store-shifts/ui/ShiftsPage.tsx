'use client';

import { CalendarDaysIcon, ClipboardCheckIcon, ClockIcon, InboxIcon } from 'lucide-react';
import { useMemo, useState } from 'react';
import { notify } from '@/shared/notify';
import { CastResponse, castApi } from '@/entities/cast';
import { AttendanceResponse, ShiftResponse, attendanceApi, shiftApi } from '@/entities/shift';
import {
  getApiErrorMessage,
  isPreconditionFailed,
  useResource,
  useVersionedWrite,
} from '@/shared/lib';
import { ConfirmDialog, RegionError, Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui';
import { attendanceByShift, castsWithAttendance } from '../lib/attendance';
import { monthRange, toDateStr } from '../lib/datetime';
import { shiftLabel } from '../lib/labels';
import { AttendanceBoard } from './AttendanceBoard';
import { AttendanceCancelDialog } from './AttendanceCancelDialog';
import { AttendanceFormModal, AttendanceFormTarget } from './AttendanceFormModal';
import { ShiftCalendar } from './ShiftCalendar';
import { ShiftDayList } from './ShiftDayList';
import { ShiftFormModal } from './ShiftFormModal';
import { ShiftRequestInbox } from './ShiftRequestInbox';
import { ShiftTimeline } from './ShiftTimeline';

const CALENDAR_TAB = 'calendar';
const TIMELINE_TAB = 'timeline';
const ATTENDANCE_TAB = 'attendance';
const REQUESTS_TAB = 'requests';

/** 出勤管理ページ。カレンダー俯瞰・日別タイムライン・当日実績・出勤希望 inbox をタブで切り替える。 */
export default function ShiftsPage() {
  const [tab, setTab] = useState<string>(CALENDAR_TAB);
  const [month, setMonth] = useState(() => {
    const now = new Date();
    return new Date(now.getFullYear(), now.getMonth(), 1);
  });
  const [selectedDate, setSelectedDate] = useState(() => toDateStr(new Date()));
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<ShiftResponse | null>(null);
  const [attendanceTargetOpen, setAttendanceTargetOpen] = useState(false);
  const [attendanceTarget, setAttendanceTarget] = useState<AttendanceFormTarget | null>(null);
  const [cancellingOpen, setCancellingOpen] = useState(false);
  const [cancelling, setCancelling] = useState<AttendanceResponse | null>(null);
  const [deletingOpen, setDeletingOpen] = useState(false);
  const [deleting, setDeleting] = useState<ShiftResponse | null>(null);

  // キャスト一覧（フォームの選択肢 + タイムラインの名前解決）。101 人以上でも氏名を解決できるよう
  // 全ページ取得する。途中まで読めた分は失敗として捨てられる — 欠けた名簿は「そのキャストは
  // 居ない」と読める
  const {
    data: castsData,
    failure: castsFailure,
    reload: loadAllCasts,
  } = useResource(async () => {
    // 最終ページは応答の総ページ数で判定する。要求件数との比較だと、サーバーが件数を上限へ
    // 丸めた時点で 1 ページ目を最終ページと誤認する
    const all: CastResponse[] = [];
    for (let page = 0; ; page += 1) {
      const res = await castApi.list({ page, size: 100, sort: 'displayOrder,id,asc' });
      all.push(...res.rows);
      if (page + 1 >= res.pageCount) break;
    }
    return all;
  });
  const casts = useMemo(() => castsData ?? [], [castsData]);

  // 表示中のタブに応じた取得区間（カレンダー = 月、タイムライン = 単日）
  const range = useMemo(
    () => (tab === CALENDAR_TAB ? monthRange(month) : { from: selectedDate, to: selectedDate }),
    [tab, month, selectedDate]
  );

  // 素早い月切替・日クリックで古いリクエストが後から解決しても、現在の range に対応する
  // 応答だけが反映される（フックのリクエスト連番による stale 応答の破棄）。
  const {
    data: shiftsData,
    setData: setShiftsData,
    isLoading: loading,
    failure: shiftsFailure,
    reload: reloadShifts,
  } = useResource(() => shiftApi.list(range), [range]);
  // 公開切替・削除・編集はどれも同じシフトの版を送るので、一つの書き込みが競合を受け持つ
  const shiftWriter = useVersionedWrite(reloadShifts);
  const shiftLocked = shiftWriter.busy || shiftWriter.conflict;
  // 読めなかった区間を空のまま見せると「この月は誰も出勤しない」に化けるため、失敗時は
  // 一覧そのものを出さない（下の失敗態へ倒す）
  const shifts = shiftsData ?? [];

  // タイムラインタブは単日の器。取り直しは deps の変化を見た効果で始まるので、日を切り替えた
  // 最初のフレームだけ月の配列が残る — 一括の宛先がその月全体へ広がらないよう、日で絞って渡す
  const dayShifts = useMemo(
    () => (shiftsData ?? []).filter(s => s.work_date === selectedDate),
    [shiftsData, selectedDate]
  );

  // 実績と欠勤は帰属営業日で引く。シフト紐づきの実績は営業日を勤務日から継承するので、
  // 単日の器が見せている日とそのまま突き合う
  const {
    data: attendancesData,
    isLoading: attendancesLoading,
    failure: attendancesFailure,
    reload: reloadAttendances,
  } = useResource(() => attendanceApi.list({ business_date: selectedDate }), [selectedDate]);

  const {
    data: absencesData,
    isLoading: absencesLoading,
    failure: absencesFailure,
    reload: reloadAbsences,
  } = useResource(
    () => attendanceApi.listAbsences({ business_date: selectedDate }),
    [selectedDate]
  );

  // 取り直しは deps の変化を見た効果で始まるので、日を切り替えた最初のフレームには前の日の
  // 配列が残る。シフトと同じく日で絞って渡す — 絞らないと、その一瞬だけ前日の実績が今日の
  // 見出しの下に並び、行内の訂正・取消が前日の行を指す
  const attendances = useMemo(
    () => (attendancesData ?? []).filter(a => a.business_date === selectedDate),
    [attendancesData, selectedDate]
  );
  const absences = useMemo(
    () => (absencesData ?? []).filter(a => a.business_date === selectedDate),
    [absencesData, selectedDate]
  );

  // シフトの編集面と日別一覧の削除口が塞ぐ相手。取得に失敗した間は空集合＝塞がないので、
  // 後端の 4xx が最後の砦になる（読み込み中の窓は一覧側が伏せて受ける）
  const attendedShifts = useMemo(() => attendanceByShift(attendances), [attendances]);
  const attendedShiftIds = useMemo(() => new Set(attendedShifts.keys()), [attendedShifts]);
  // 同じ営業日に実績を持つキャストは二本目を記録できない（ADR 0014 の一意性）
  const walkInCastOptions = useMemo(() => {
    const attended = castsWithAttendance(attendances);
    return casts.filter(c => c.id !== undefined && !attended.has(c.id));
  }, [casts, attendances]);

  /** 実績を書き換えたら、欠勤の導出も編集面の可否も同じ書き込みで変わる。 */
  const reloadAttendanceViews = async () => {
    await Promise.all([reloadAttendances(), reloadAbsences()]);
  };
  // 訂正と取消は同じ実績の版を送るので、一つの書き込みが競合を受け持つ
  const attendanceWriter = useVersionedWrite(reloadAttendanceViews);

  /** 公開切替の応答の行で一覧の行を差し替える。次の切替が取り直しを待たずに新しい版を送れる。 */
  const replaceShift = (saved: ShiftResponse) =>
    setShiftsData(rows => rows && rows.map(s => (s.id === saved.id ? saved : s)));

  /**
   * 公開可否を切り替える。行内の目玉とパネルの Switch・一括はすべてここへ入る — 二つの入口が
   * 同じ状態を映すのは、切替がこの一箇所を通るから。
   *
   * <p>一括は UI 上の操作にすぎず、データは行ごとにその行の版で更新する（一括エンドポイントは無い — ADR 0015）。
   * 通った行は落ちた行があっても応答で差し替える。版の競合で落ちた行があれば一覧を取り直す。
   */
  const changePublication = async (targets: ShiftResponse[], published: boolean) => {
    const rows = targets.filter(s => s.id !== undefined);
    if (rows.length === 0) return;
    let failedCount = 0;
    const outcome = await shiftWriter.write(
      async () => {
        const results = await Promise.allSettled(
          rows.map(s => shiftApi.changePublication(s.id, published, s.version))
        );
        // 取り直しに倒すと、切り替えたばかりのタイムラインが読み込み表示で一瞬消える
        results.forEach(r => r.status === 'fulfilled' && replaceShift(r.value));
        const rejected = results.filter(r => r.status === 'rejected');
        failedCount = rejected.length;
        // 版の競合を優先して投げる。競合の扱い（取り直し）が他の失敗より先に要る
        const stale = rejected.find(r => isPreconditionFailed(r.reason)) ?? rejected[0];
        if (stale) throw stale.reason;
      },
      {
        success: `${rows.length}件のシフトを${published ? '公開' : '非公開に'}しました`,
        failure: (error, kind) => {
          if (kind === 'conflict')
            notify.warning(
              `他の操作で更新されたシフトがあるため、${failedCount}件の公開状態を変更できませんでした。最新の状態を表示します`
            );
          else if (failedCount === rows.length)
            notify.error(getApiErrorMessage(error, '公開状態の変更に失敗しました'));
          else notify.error(`${failedCount}件のシフトの公開状態を変更できませんでした`);
        },
      }
    );
    if (outcome === 'conflict') await shiftWriter.reload();
  };

  /** 確認を経た削除。版は確認の時点の一覧の行から引く。行が消えるので取り直しで映す。 */
  const deleteShift = async (target: ShiftResponse) => {
    const version = shifts.find(s => s.id === target.id)?.version;
    if (version === undefined) {
      notify.error('このシフトは一覧に見つかりません。削除された可能性があります');
      return;
    }
    const outcome = await shiftWriter.write(() => shiftApi.delete(target.id, version), {
      success: 'シフトを削除しました',
      failure: (error, kind) => {
        if (kind === 'conflict')
          notify.warning(
            getApiErrorMessage(
              error,
              '他の操作で更新されたため削除できませんでした。最新の状態を表示します'
            )
          );
        else notify.error(getApiErrorMessage(error, 'シフトの削除に失敗しました'));
      },
      // 取り直しが終わるまで削除口を塞ぐ。消えた行をもう一度削除させない
      onSuccess: () => shiftWriter.reload(),
    });
    if (outcome === 'conflict') await shiftWriter.reload();
    // 確認ダイアログは押した時点で閉じるので、送らなかったことを黙って捨てない
    else if (outcome === 'refused')
      notify.error('前の操作が終わってから、もう一度実行してください');
  };

  const openAdd = () => {
    setEditing(null);
    setModalOpen(true);
  };
  const openEdit = (shift: ShiftResponse) => {
    setEditing(shift);
    setModalOpen(true);
  };
  const selectDay = (date: string) => {
    setSelectedDate(date);
    setTab(TIMELINE_TAB);
  };

  // カレンダーは取得失敗で器ごと失敗態に差し替える。タイムラインは日付ナビが復旧経路を
  // 兼ねる（別の日へ動けば取り直す）ため、ヘッダを残して本体だけが失敗を名乗る。
  const shiftsError = (
    <RegionError
      message="シフトの取得に失敗しました"
      onRetry={() => void shiftWriter.reload()}
      className="justify-center p-8"
    />
  );

  // 既定・ホバーの文字色はプリミティブに任せ、選択中だけをプライマリの下線と文字色で示す。
  const tabTriggerClass =
    'h-auto flex-none rounded-none border-0 border-b-2 border-transparent px-1 py-3 text-sm font-medium shadow-none after:hidden data-[state=active]:border-primary data-[state=active]:bg-transparent data-[state=active]:text-primary-strong data-[state=active]:shadow-none';

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-foreground">出勤管理</h1>
        <p className="mt-1 text-sm text-muted-foreground">
          キャストの出勤シフトを登録・確認できます。
        </p>
      </div>

      {/* 名簿は 3 つの子（タイムラインの名前解決・フォームの選択肢・inbox の申請者名）へ渡るため、
          失敗はどれか 1 つの中ではなく頁の高さで名乗る */}
      {castsFailure !== null && (
        <RegionError message="キャストの取得に失敗しました" onRetry={() => void loadAllCasts()} />
      )}

      <Tabs value={tab} onValueChange={setTab} className="gap-0">
        <TabsList
          variant="line"
          className="h-auto w-full justify-start gap-6 rounded-none border-b p-0"
        >
          <TabsTrigger value={CALENDAR_TAB} className={tabTriggerClass}>
            <span className="inline-flex items-center gap-1.5">
              <CalendarDaysIcon className="h-4 w-4" />
              カレンダー
            </span>
          </TabsTrigger>
          <TabsTrigger value={TIMELINE_TAB} className={tabTriggerClass}>
            <span className="inline-flex items-center gap-1.5">
              <ClockIcon className="h-4 w-4" />
              タイムライン
            </span>
          </TabsTrigger>
          <TabsTrigger value={ATTENDANCE_TAB} className={tabTriggerClass}>
            <span className="inline-flex items-center gap-1.5">
              <ClipboardCheckIcon className="h-4 w-4" />
              当日実績
            </span>
          </TabsTrigger>
          <TabsTrigger value={REQUESTS_TAB} className={tabTriggerClass}>
            <span className="inline-flex items-center gap-1.5">
              <InboxIcon className="h-4 w-4" />
              出勤希望
            </span>
          </TabsTrigger>
        </TabsList>
        <TabsContent value={CALENDAR_TAB} className="mt-6">
          {shiftsFailure !== null ? (
            shiftsError
          ) : (
            <ShiftCalendar
              month={month}
              shifts={shifts}
              onPrevMonth={() => setMonth(m => new Date(m.getFullYear(), m.getMonth() - 1, 1))}
              onNextMonth={() => setMonth(m => new Date(m.getFullYear(), m.getMonth() + 1, 1))}
              onSelectDate={selectDay}
            />
          )}
        </TabsContent>
        <TabsContent value={TIMELINE_TAB} className="mt-6 space-y-6">
          <ShiftTimeline
            date={selectedDate}
            shifts={dayShifts}
            casts={casts}
            loading={loading}
            failure={{ failed: shiftsFailure !== null, onRetry: () => void shiftWriter.reload() }}
            onChangeDate={setSelectedDate}
            onAddShift={openAdd}
            onEditShift={openEdit}
            publishing={shiftLocked}
            onChangePublication={(targets, published) => void changePublication(targets, published)}
          />
          {/* 取得失敗はタイムラインが名乗る。同じ取得を映すパネルにまで二重に名乗らせず、
              読めていない間は 0 件と読める姿も出さない。空の日もタイムラインが名乗る側 */}
          {shiftsFailure === null && !loading && dayShifts.length > 0 && (
            <ShiftDayList
              shifts={dayShifts}
              casts={casts}
              publishing={shiftLocked}
              deleting={shiftLocked}
              attendedShiftIds={attendedShiftIds}
              attendanceLoading={attendancesLoading}
              onChangePublication={(targets, published) =>
                void changePublication(targets, published)
              }
              onDelete={value => {
                setDeleting(value);
                setDeletingOpen(true);
              }}
            />
          )}
        </TabsContent>
        <TabsContent value={ATTENDANCE_TAB} className="mt-6">
          {/* 三つの取得は同じ日で同時に始まる。欠勤だけ遅れて届く間に行を描くと、その姿は
              「誰も休んでいない」と読めるので、読み込み中は器ごと待たせる */}
          <AttendanceBoard
            date={selectedDate}
            shifts={dayShifts}
            attendances={attendances}
            absences={absences}
            casts={casts}
            loading={loading || attendancesLoading || absencesLoading}
            recordsFailure={{
              failed: shiftsFailure !== null || attendancesFailure !== null,
              onRetry: () => {
                void shiftWriter.reload();
                void attendanceWriter.reload();
              },
            }}
            absencesFailure={{
              failed: absencesFailure !== null,
              onRetry: () => void reloadAbsences(),
            }}
            onChangeDate={setSelectedDate}
            onOpenForm={value => {
              setAttendanceTarget(value);
              setAttendanceTargetOpen(true);
            }}
            onCancel={value => {
              setCancelling(value);
              setCancellingOpen(true);
            }}
          />
        </TabsContent>
        <TabsContent value={REQUESTS_TAB} className="mt-6">
          <ShiftRequestInbox casts={casts} onApproved={() => void shiftWriter.reload()} />
        </TabsContent>
      </Tabs>

      <ShiftFormModal
        open={modalOpen}
        onClose={() => setModalOpen(false)}
        casts={casts}
        editing={editing}
        version={editing === null ? undefined : shifts.find(s => s.id === editing.id)?.version}
        writer={shiftWriter}
        hasAttendance={editing?.id !== undefined && attendedShifts.has(editing.id)}
        defaultDate={selectedDate}
        onSaved={() => void shiftWriter.reload()}
      />

      <AttendanceFormModal
        open={attendanceTargetOpen}
        onClose={() => setAttendanceTargetOpen(false)}
        target={attendanceTarget}
        castOptions={walkInCastOptions}
        casts={casts}
        defaultDate={selectedDate}
        version={
          attendanceTarget?.attendance
            ? attendances.find(a => a.id === attendanceTarget.attendance?.id)?.version
            : undefined
        }
        writer={attendanceWriter}
        onSaved={() => void attendanceWriter.reload()}
      />

      <AttendanceCancelDialog
        open={cancellingOpen}
        onClose={() => setCancellingOpen(false)}
        attendance={cancelling}
        version={
          cancelling === null ? undefined : attendances.find(a => a.id === cancelling.id)?.version
        }
        writer={attendanceWriter}
        onCancelled={() => void attendanceWriter.reload()}
      />

      {/* 一覧の行から呼ばれるので、どの行を消すのかは確認の側でも名乗る */}
      <ConfirmDialog
        open={deletingOpen}
        title="このシフトを削除しますか？"
        description={deleting === null ? undefined : shiftLabel(deleting, casts)}
        onConfirm={() => deleting !== null && void deleteShift(deleting)}
        onClose={() => setDeletingOpen(false)}
      />
    </div>
  );
}
