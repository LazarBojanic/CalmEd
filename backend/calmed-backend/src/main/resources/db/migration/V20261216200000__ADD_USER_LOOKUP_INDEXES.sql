SET LOCAL lock_timeout = '5s';

CREATE INDEX payment_user_id_idx
    ON public.payment (user_id);

CREATE INDEX refresh_token_user_id_idx
    ON public.refresh_token (user_id);

CREATE INDEX user_info_tics_user_id_idx
    ON public.user_info_tics (user_id);

CREATE INDEX user_program_user_id_idx
    ON public.user_program (user_id);

CREATE INDEX store_entitlement_user_id_idx
    ON public.store_entitlement (user_id);