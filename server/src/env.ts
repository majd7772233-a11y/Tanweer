export interface Env {
  DB: D1Database;
  CHAT: DurableObjectNamespace;
  JWT_SECRET?: string;
  SESSION_PEPPER?: string;
  PASSWORD_PEPPER?: string;
  TANWEER_OWNER_SECRET?: string;
  ENVIRONMENT?: string;
  FCM_PROJECT_ID?: string;
  FCM_SERVICE_ACCOUNT_JSON?: string;
  LESSON_PROGRESS_RECEIPT_SECRET?: string;
}

export interface UserContext {
  userId: string;
  phoneNumber: string;
  fullName: string;
  gradeId: number;
  sectionId: string;
  role: string;
  deviceId?: string;
  defaultGroupId?: string;
}
