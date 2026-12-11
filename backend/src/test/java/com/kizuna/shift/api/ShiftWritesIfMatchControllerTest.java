package com.kizuna.shift.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.shift.api.dto.AttendanceMapperImpl;
import com.kizuna.shift.api.dto.ShiftMapperImpl;
import com.kizuna.shift.api.dto.ShiftRequestMapperImpl;
import com.kizuna.shift.application.AttendanceService;
import com.kizuna.shift.application.ShiftLineageService;
import com.kizuna.shift.application.ShiftRequestService;
import com.kizuna.shift.application.ShiftService;
import com.kizuna.shift.application.ShiftViews.ShiftView;
import com.kizuna.shift.domain.Attendance;
import com.kizuna.shift.domain.AttendanceStateException;
import com.kizuna.shift.domain.Shift;
import com.kizuna.shift.domain.ShiftRequest;
import com.kizuna.shift.domain.ShiftRequestStateException;
import com.kizuna.shift.domain.ShiftStatus;
import com.kizuna.user.application.StoreScopeResolver;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** シフト・出勤希望・当日実績の既存の行への書き込みが、URL の指す行の版を If-Match で受けることの単体テスト。 */
@WebMvcTest({ShiftController.class, ShiftRequestController.class, AttendanceController.class})
@Import({
  ShiftWritesIfMatchControllerTest.MethodSecurityConfig.class,
  StoreScopeHolder.class,
  ShiftMapperImpl.class,
  ShiftRequestMapperImpl.class,
  AttendanceMapperImpl.class
})
class ShiftWritesIfMatchControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final long STORE = 7L;
  private static final long ACTOR = 42L;
  private static final String SHIFT_UPDATE = "{\"start_time\":\"11:00:00\"}";
  private static final String PUBLICATION = "{\"published\":false}";
  private static final String CORRECTION =
      "{\"business_date\":\"2030-01-02\",\"actual_start_at\":\"2030-01-02T10:00:00\"}";
  private static final String CANCELLATION = "{\"reason\":\"誤記録\"}";

  @Autowired private MockMvc mockMvc;

  @MockitoBean private ShiftService shiftService;
  @MockitoBean private ShiftLineageService shiftLineageService;
  @MockitoBean private ShiftRequestService shiftRequestService;
  @MockitoBean private AttendanceService attendanceService;
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean private StoreScopeResolver storeScopeResolver;

  @BeforeEach
  void scope() {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE)));
  }

  private ResultActions write(MockHttpServletRequestBuilder request, String ifMatch, String body)
      throws Exception {
    request.with(jwtUser(ACTOR, "PERM_SHIFT_MANAGE")).header("X-Store-ID", Long.toString(STORE));
    if (body != null) request.contentType("application/json").content(body);
    if (ifMatch != null) request.header("If-Match", ifMatch);
    return mockMvc.perform(request);
  }

  private static <T> T versioned(T entity, long version) {
    ReflectionTestUtils.setField(entity, "id", "x");
    ReflectionTestUtils.setField(entity, "version", version);
    return entity;
  }

  private static ShiftView shiftView(long version) {
    Shift shift =
        Shift.builder()
            .castId("c")
            .workDate(LocalDate.of(2030, 1, 2))
            .startTime(LocalTime.of(11, 0))
            .endTime(LocalTime.of(18, 0))
            .status(ShiftStatus.CONFIRMED)
            .build();
    return new ShiftView(versioned(shift, version), LocalTime.of(6, 0));
  }

  private static ShiftRequest request(long version) {
    return versioned(
        ShiftRequest.builder()
            .castId("c")
            .workDate(LocalDate.of(2030, 1, 2))
            .startTime(LocalTime.of(11, 0))
            .endTime(LocalTime.of(18, 0))
            .build(),
        version);
  }

  private static Attendance attendance(long version) {
    return versioned(
        Attendance.record(
            STORE,
            "c",
            null,
            LocalDate.of(2030, 1, 2),
            LocalDateTime.of(2030, 1, 2, 10, 0),
            null,
            null,
            ACTOR),
        version);
  }

  @Test
  @DisplayName("7 つの書き込みは If-Match の版をサービスへ渡し、応答は書いた後の版を返すこと")
  void writesTakeTheAddressedRowVersionFromIfMatch() throws Exception {
    when(shiftService.update(eq(STORE), eq("s"), eq(1L), any(), eq(ACTOR)))
        .thenReturn(shiftView(2));
    when(shiftService.changePublication(STORE, "s", 2L, false, ACTOR)).thenReturn(shiftView(3));
    when(shiftRequestService.approve(STORE, "r", 4L, null, ACTOR)).thenReturn(request(5));
    when(shiftRequestService.decline(STORE, "r", 5L, ACTOR)).thenReturn(request(6));
    when(attendanceService.correct(eq(STORE), eq("a"), eq(6L), any(), eq(ACTOR)))
        .thenReturn(attendance(7));

    write(put("/shifts/s"), "\"1\"", SHIFT_UPDATE)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(2));
    write(put("/shifts/s/publication"), "\"2\"", PUBLICATION)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(3));
    write(delete("/shifts/s"), "\"3\"", null).andExpect(status().isNoContent());
    write(post("/shift-requests/r/approval"), "\"4\"", null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(5));
    write(post("/shift-requests/r/rejection"), "\"5\"", null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(6));
    write(put("/attendances/a"), "\"6\"", CORRECTION)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(7));
    write(post("/attendances/a/cancellation"), "\"7\"", CANCELLATION)
        .andExpect(status().isNoContent());

    verify(shiftService).delete(STORE, "s", 3L, ACTOR);
    verify(attendanceService).cancel(STORE, "a", 7L, "誤記録", ACTOR);
  }

  @Test
  @DisplayName("If-Match の欠落は 428、形式違いは 400 で、サービスに届かないこと")
  void missingIfMatchIs428AndMalformedIs400() throws Exception {
    write(put("/shifts/s"), null, SHIFT_UPDATE).andExpect(status().is(428));
    write(put("/shifts/s/publication"), null, PUBLICATION).andExpect(status().is(428));
    write(delete("/shifts/s"), null, null).andExpect(status().is(428));
    write(post("/shift-requests/r/approval"), null, null).andExpect(status().is(428));
    write(post("/shift-requests/r/rejection"), null, null).andExpect(status().is(428));
    write(put("/attendances/a"), null, CORRECTION).andExpect(status().is(428));
    write(post("/attendances/a/cancellation"), null, CANCELLATION).andExpect(status().is(428));

    write(put("/shifts/s"), "1", SHIFT_UPDATE).andExpect(status().isBadRequest());
    write(put("/shifts/s/publication"), "W/\"1\"", PUBLICATION).andExpect(status().isBadRequest());
    write(delete("/shifts/s"), "\"-1\"", null).andExpect(status().isBadRequest());
    write(post("/shift-requests/r/approval"), "\"x\"", null).andExpect(status().isBadRequest());
    write(post("/shift-requests/r/rejection"), "*", null).andExpect(status().isBadRequest());
    write(put("/attendances/a"), "\"1\", \"2\"", CORRECTION).andExpect(status().isBadRequest());
    write(post("/attendances/a/cancellation"), "", CANCELLATION).andExpect(status().isBadRequest());

    verifyNoInteractions(shiftService, shiftRequestService, attendanceService);
  }

  @Test
  @DisplayName("古い版は 412、業務上の拒否は従来どおり 409 と 400 のままであること")
  void staleVersionIs412AndBusinessRejectionsKeepTheirStatus() throws Exception {
    var stale = new PreconditionFailedException("他の操作で更新されています");
    when(shiftService.update(eq(STORE), eq("s"), eq(1L), any(), eq(ACTOR))).thenThrow(stale);
    when(shiftService.changePublication(STORE, "s", 1L, false, ACTOR)).thenThrow(stale);
    doThrow(stale).when(shiftService).delete(STORE, "s", 1L, ACTOR);
    when(shiftRequestService.approve(STORE, "r", 1L, null, ACTOR)).thenThrow(stale);
    when(shiftRequestService.decline(STORE, "r", 1L, ACTOR)).thenThrow(stale);
    when(attendanceService.correct(eq(STORE), eq("a"), eq(1L), any(), eq(ACTOR))).thenThrow(stale);
    doThrow(stale).when(attendanceService).cancel(STORE, "a", 1L, "誤記録", ACTOR);

    write(put("/shifts/s"), "\"1\"", SHIFT_UPDATE).andExpect(status().isPreconditionFailed());
    write(put("/shifts/s/publication"), "\"1\"", PUBLICATION)
        .andExpect(status().isPreconditionFailed());
    write(delete("/shifts/s"), "\"1\"", null).andExpect(status().isPreconditionFailed());
    write(post("/shift-requests/r/approval"), "\"1\"", null)
        .andExpect(status().isPreconditionFailed());
    write(post("/shift-requests/r/rejection"), "\"1\"", null)
        .andExpect(status().isPreconditionFailed());
    write(put("/attendances/a"), "\"1\"", CORRECTION).andExpect(status().isPreconditionFailed());
    write(post("/attendances/a/cancellation"), "\"1\"", CANCELLATION)
        .andExpect(status().isPreconditionFailed());

    doThrow(new ConflictException("実績が記録されているシフトは削除できません"))
        .when(shiftService)
        .delete(STORE, "s", 2L, ACTOR);
    when(shiftRequestService.decline(STORE, "r", 2L, ACTOR))
        .thenThrow(new ShiftRequestStateException("この出勤希望は既に処理済みです"));
    doThrow(new AttendanceStateException("既に取消済みの実績です"))
        .when(attendanceService)
        .cancel(STORE, "a", 2L, "誤記録", ACTOR);

    write(delete("/shifts/s"), "\"2\"", null).andExpect(status().isConflict());
    write(post("/shift-requests/r/rejection"), "\"2\"", null).andExpect(status().isBadRequest());
    write(post("/attendances/a/cancellation"), "\"2\"", CANCELLATION)
        .andExpect(status().isBadRequest());
  }
}
