import { describe, it, expect } from 'vitest';
import {
  mapGroup,
  mapScheduleSlot,
  mapHomework,
  mapExam,
  mapSchoolEvent,
  mapContent,
  mapIssue,
  mapIssueComment,
  mapChatMessage,
} from '../src/lib/mappers';

describe('Server-to-Android Mappers (snake_case -> camelCase Contract)', () => {
  it('maps GroupEntity to GroupItem', () => {
    const raw = {
      id: 'class_10_A',
      name: 'الصف العاشر أ',
      type: 'CLASS',
      description: 'شعبة أ',
      icon: '🏫',
      role: 'ADMIN',
      member_count: 32,
    };
    const mapped = mapGroup(raw);
    expect(mapped.id).toBe('class_10_A');
    expect(mapped.memberCount).toBe(32);
    expect(mapped.role).toBe('ADMIN');
    expect((mapped as any).member_count).toBeUndefined();
  });

  it('fails closed for unknown group visibility without rewriting valid private/public values', () => {
    expect(mapGroup({ id: 'legacy', type: 'OPTIONAL' }).visibility).toBe('PRIVATE');
    expect(mapGroup({ id: 'bad', type: 'OPTIONAL', visibility: 'UNKNOWN' }).visibility).toBe('PRIVATE');
    expect(mapGroup({ id: 'private', type: 'OPTIONAL', visibility: ' private ' }).visibility).toBe('PRIVATE');
    expect(mapGroup({ id: 'public', type: 'OPTIONAL', visibility: 'public' }).visibility).toBe('PUBLIC');
  });

  it('maps ScheduleSlot correctly', () => {
    const raw = {
      id: 'slot_1',
      day_of_week: 0,
      slot_order: 1,
      subject_id: 'math',
      subject_name: 'الرياضيات',
      subject_icon: '📐',
      color_hex: '#00E5FF',
      start_time: '08:00',
      end_time: '08:45',
    };
    const mapped = mapScheduleSlot(raw);
    expect(mapped.dayOfWeek).toBe(0);
    expect(mapped.slotOrder).toBe(1);
    expect(mapped.subjectId).toBe('math');
    expect(mapped.subjectName).toBe('الرياضيات');
    expect(mapped.startTime).toBe('08:00');
    expect((mapped as any).day_of_week).toBeUndefined();
  });

  it('maps Homework correctly', () => {
    const raw = {
      id: 'hw_123',
      group_id: 'grp_1',
      study_date: '2026-09-30',
      due_date: '2026-10-01',
      subject_id: 'physics',
      title: 'واجب الكهرباء',
      details: 'حل ص 45',
      page_numbers: '45',
      question_numbers: '1-4',
      task_type: 'HOMEWORK',
      subject_name: 'الفيزياء',
      subject_icon: '⚡',
      color_hex: '#7C4DFF',
      is_completed: 1,
      is_official: 1,
      created_by: 'exam_owner_1',
      created_at: 1700000000000,
    };
    const mapped = mapHomework(raw);
    expect(mapped.groupId).toBe('grp_1');
    expect(mapped.studyDate).toBe('2026-09-30');
    expect(mapped.dueDate).toBe('2026-10-01');
    expect(mapped.pageNumbers).toBe('45');
    expect(mapped.isCompleted).toBe(true);
    expect(mapped.isOfficial).toBe(true);
    expect(mapped.createdBy).toBe("exam_owner_1");
    expect((mapped as any).group_id).toBeUndefined();
  });

  it('normalizes legacy QUIZ exams to the supported MONTHLY category and maps official status', () => {
    const legacyQuiz = mapExam({
      id: 'exam_legacy_quiz',
      group_id: 'grp_1',
      exam_date: '2026-10-15',
      subject_id: 'math',
      title: 'اختبار قديم',
      exam_type: 'QUIZ',
      is_official: 1,
      created_by: 'exam_owner_1',
      created_at: 1700000000000,
    });

    expect(legacyQuiz.examType).toBe('MONTHLY');
    expect(legacyQuiz.isOfficial).toBe(true);
    expect(legacyQuiz.createdBy).toBe('exam_owner_1');
    expect((legacyQuiz as any).exam_type).toBeUndefined();

    expect(mapExam({ exam_type: 'ORAL' }).examType).toBe('ORAL');
    expect(mapExam({ exam_type: 'MIDTERM' }).examType).toBe('MIDTERM');
    expect(mapExam({ exam_type: 'FINAL' }).examType).toBe('FINAL');
  });

  it('preserves the event creator ID for owner-only client actions', () => {
    const mapped = mapSchoolEvent({
      id: 'evt_owner_1',
      group_id: 'class_10_A',
      created_by: 'usr_event_owner_7',
      event_date: '2026-11-19',
      title: 'فعالية المنشئ',
      category: 'ACTIVITY',
      created_at: 1700000000000,
    });

    expect(mapped.createdBy).toBe('usr_event_owner_7');
    expect((mapped as any).created_by).toBeUndefined();
  });
  it('maps Content & Media items correctly', () => {
    const rawContent = {
      id: 'cnt_123',
      group_id: 'grp_1',
      created_by: 'usr_author_123',
      study_date: '2026-09-30',
      subject_id: 'chemistry',
      type: 'LESSON',
      title: 'درس الكيمياء العضوية',
      description: 'شرح السبورة',
      author_name: 'أحمد علي',
      author_grade_section: 'أول ثانوي — أ',
      views_count: 15,
      useful_count: 8,
      created_at: 1700000000000,
      subject_name: 'الكيمياء',
      subject_icon: '🧪',
      color_hex: '#00E676',
    };
    const rawMedia = [
      {
        id: 'med_1',
        page_order: 1,
        url: 'https://tanweer.magd.workers.dev/api/v1/media/med_1',
        mime_type: 'image/jpeg',
        file_size: 450000,
        checksum: 'sha256:lesson-page-1',
      },
    ];
    const mapped = mapContent(rawContent, rawMedia);
    expect(mapped.groupId).toBe('grp_1');
    expect(mapped.createdBy).toBe('usr_author_123');
    expect(mapped.authorGradeSection).toBe('أول ثانوي — أ');
    expect(mapped.viewsCount).toBe(15);
    expect(mapped.usefulCount).toBe(8);
    expect(mapped.media.length).toBe(1);
    expect(mapped.media[0].pageOrder).toBe(1);
    expect(mapped.media[0].fileSize).toBe(450000);
    expect(mapped.media[0].checksum).toBe('sha256:lesson-page-1');
    expect((mapped as any).author_grade_section).toBeUndefined();
  });

  it('maps the stable issue creator ID for owner-only actions', () => {
    const mapped = mapIssue({
      id: 'issue_owner_1',
      group_id: 'class_10_A',
      created_by: 'usr_issue_owner_9',
      author_name: '??? ???? ???????',
      title: '???? ??????',
      comments_count: 2,
      created_at: 1700000000000,
    });

    expect(mapped.createdByUserId).toBe('usr_issue_owner_9');
    expect(mapped.authorName).toBe('??? ???? ???????');
    expect((mapped as any).created_by).toBeUndefined();
  });

  it('preserves the verified-teacher-answer marker in the issue comment contract', () => {
    const teacherAnswer = mapIssueComment({
      id: 'comment_teacher',
      issue_id: 'issue_1',
      user_id: 'teacher_1',
      author_name: 'معلم المادة',
      comment: 'هذا هو الحل الصحيح',
      is_best_answer: 0,
      is_teacher_answer: 1,
      created_at: 1700000000000,
    });
    const studentComment = mapIssueComment({
      id: 'comment_student',
      issue_id: 'issue_1',
      user_id: 'student_1',
      author_name: 'طالب',
      comment: 'هل يمكن التوضيح؟',
      is_best_answer: 0,
      is_teacher_answer: 0,
      created_at: 1700000001000,
    });

    expect(teacherAnswer.isTeacherAnswer).toBe(true);
    expect(studentComment.isTeacherAnswer).toBe(false);
    expect((teacherAnswer as any).is_teacher_answer).toBeUndefined();
  });

  it('maps persisted system events without impersonating a user account', () => {
    const mapped = mapChatMessage({
      id: 'event-1',
      group_id: 'group-1',
      sender_id: null,
      sender_name: null,
      text: null,
      timestamp: 1700000000000,
      message_type: 'SYSTEM',
      system_event_type: 'MEMBER_JOINED',
      system_event_payload: JSON.stringify({ displayText: '???? ??? ???? ??? ????????.' }),
    });

    expect(mapped.messageType).toBe('SYSTEM');
    expect(mapped.senderId).toBe('SYSTEM_EVENT');
    expect(mapped.senderName).toBe('Tanweer');
    expect(mapped.systemEventType).toBe('MEMBER_JOINED');
    expect(mapped.text).toBe('???? ??? ???? ??? ????????.');
  });

  it('maps Chat message correctly', () => {
    const raw = {
      id: 'msg_1',
      group_id: 'grp_1',
      sender_id: 'usr_1',
      sender_name: 'محمد',
      sender_grade_section: 'تاسع — ب',
      text: 'السلام عليكم',
      timestamp: 1700000000000,
    };
    const mapped = mapChatMessage(raw);
    expect(mapped.senderId).toBe('usr_1');
    expect(mapped.senderName).toBe('محمد');
    expect(mapped.senderGradeSection).toBe('تاسع — ب');
    expect(mapped.status).toBe('SENT_TO_SERVER');
    expect(mapped.messageType).toBe('USER');
    expect(mapped.recipientCount).toBe(0);
    expect(mapped.deliveredCount).toBe(0);
    expect(mapped.readCount).toBe(0);
    expect(mapped.reactions).toEqual([]);
  });
});
