-- 只用于本次新建的教学库，与 RBAC3 四个自举身份的 subject、登录号一一对应。
USE rbac_course;
START TRANSACTION;
INSERT INTO teacher(user_id,employee_no,name,creator,created_at,modifier,modi_at)
VALUES ('sso-super-admin','admin','系统超级管理员','bootstrap',NOW(),'bootstrap',NOW()),
       ('sso-mock-teacher','T1001','张院长','bootstrap',NOW(),'bootstrap',NOW()),
       ('sso-dual-teacher','T1002','李双岗老师','bootstrap',NOW(),'bootstrap',NOW());
INSERT INTO student(user_id,student_no,name,creator,created_at,modifier,modi_at)
VALUES ('sso-mock-student','20260001','王同学','bootstrap',NOW(),'bootstrap',NOW());
COMMIT;
