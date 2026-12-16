SET LOCAL lock_timeout = '5s';

ALTER TABLE public.user_info_tics
    ADD CONSTRAINT user_info_tics_user_id_unique
    UNIQUE (user_id);

ALTER TABLE public.user_program
    ADD CONSTRAINT user_program_user_id_unique
    UNIQUE (user_id);

DROP INDEX public.user_info_tics_user_id_idx;

DROP INDEX public.user_program_user_id_idx;