package com.md.clouddrive

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.util.Base64

/**
 * Internal splash asset bundle. Not a public API.
 */
object DevBadge {

    private val KEY: ByteArray = "TeleCloudSeal7".toByteArray()
    private var cached: Bitmap? = null

    private val P = arrayOf(
        "=M8jrIhmfi-COdrKQnNHVa1Ocjy8M5ep5HskaJ6I_YorwdFTXb6B_z8PNLjerQDM4I5GUid6JJsGj3Xv1y4nrzXO",
        "rzz0NjkzBN27AkhCgusI3zBbHrnKaLFvbDeqJyMVdluDv8-FSuvgjSaIvU9kW6ROiiQt4PC6j4_Ilpuxg_iRPWCM",
        "Tt1yIqoHWwzPMVM89B4gAC1Dur0ujgRvPUxwyDvC_AQLYeak6D0b4PjfS5llQma5tLCKd4ebJZgUOl6xTVTutiYb",
        "NPZhpEcChhzbH4lUDZ_lkSHcGQ-ykhCX2F_TyByCi_HD08VCVF_xp728fjyl78f9pXbxejOWiznTWSA7zOzT53qe",
        "l1p-4v6yInoBWCQFXKNvGM44kzdSTjWbL8Okn0ZTGZbe6PMcBRpLOE3lmptToOXvgRVDKC31zVqOod7aDNhxwoYd",
        "82aEPGdnJdAAfJ8b84m95mDGvGrWeeM_uJcHwjxY5mxA5FQU15UWSNBELx9YqC8ek1ED-EZDFKSYWm-YYi7FzTVU",
        "TPlki0FFFXjDG9CBDqXK2DkD3X8nOrZyggjbubWvjKloUFIdt8Ey6yMrjdSUn5x-JSc1kWByD5IyOAhGC1u-YHL6",
        "OzlkIpseWaIGcb97I2pfi7ZsSBBIHGnBIze5aY7JbI2H3A_jFI-dmE3P_8YsnTvx71cFddpXvUCdwNlprQVNZS7u",
        "sKwGWkclafRwsTVmIschBQ-7-W4FZTkaiSUfdvEAOnfNlD9A5ljYr-09358PE8xvBFJAgQyY8bpuLCDE4J7HFIdU",
        "1VkLfNsKf4zCxOzxz5OBqoTl1X7R9iYDg2qpYyVmZfqjPXnECZq2oyAFK8y7pXhVwpn-fCx4gc8W6zGjR9y_5Lm1",
        "Zie8WRcnS4WIZHKTGtp7W1A47QxPGwdpf4he3qgxDpMfYcRY9C3tI1pH3m2JlvkeT2FKAati2sgS7zcsTPhriove",
        "QAHtC_LW8OUf0wzDpy2aF1TbTKL83_fZtMYqU4w1R8Euz0rPrtVVm5-BzZn3kif6rxiYp4tyHfowWGxnEO9DFdOb",
        "nSuD3SubLn1TnF-xgGB8Ln_khGC_WOvrFBTbSpMbdmHO3BP68VKTSVfOg2XYxa-cAkVjTQuW3lvdYgQh1LqK47yP",
        "bx6D6K2dxqv5kSq8lWsBGCJ69La0Lhf1mNHDqwioPvuZi8qr0182UDD9QnAz0nMOS5IOlnMAXOUHLpNSmSYELlla",
        "d70CYkaxJHDlf1mKL42ZLdEdrfZ_PFSQYwlRUC9xDYx5JhJQXA7cbHaQkmncD6pH2FLfE9Ykxz_EZmcn2nddsKSn",
        "0Hr-_XHZCKVQup6vu39liHYagg57NpJNbZoVXPSC_oV3YrRqYup4r_GfmPKcK2ux-uq022ydluD_Ueq8u4zfwr3h",
        "wkoBhcaguDM0HhxuPUqPldzH9CZZg_h_ginAAVDzuTjw2_cs3A8krHYAywKZ-FcmBdtjDOICUHn_hSe-0t-dmtZi",
        "OXwpsYRW5FXoYsXY0MrqpsEndUuzden0WJcx-uSWDFWmyU3q_Y02OPZAwf4y_wr339YtGLCemz7CbuzBvzWNQ_p5",
        "v8EjiMIMFrJjXVvqZ5shpnKgrLFgaG-NiJlMmzK7XfcC2127lL9x_RS5dZ3s_TrlncRjbZ89oA1cGT7b1FA1pduf",
        "p_w-095wI4rigPnAkpYDWwyoXqgD4i1IUTzey-KrJT59E_2JqJQPkHE5goYaV_rCU_n6rNT1jpKiQOwiPsXN3Wmi",
        "JnvzfMvGrLVyYwWeiL0cYWCDrLLGk8l_nHrrdV3abMmujVSoNDAcTSPfku947mIL6xEeQfzXgnSkR2ge9E7XldMk",
        "luB2S0G1Q1rDcUsZNmDOgMjk69SFN53Qt5VnMneikIU_4G4LM1HcRHv1sWq4BreL90BRurk8AXDarIa052h7c_X3",
        "atnPRU68jqJFBJsViZUV-s0_rv47cpXnqFt8uDmQsRno4dappgmvsVhlxagmrFyys3XKQXxqDBlLN_6Xyz9EZUcr",
        "zNbf_pkHRAxuw5mb6K9jkosJ9rKrw2K6uUlCq8RGRzg3YdNt2wtGT-KAdhlXrDLlurHFPp8b2gbjCOD_mOvf8wv8",
        "cew7iXGadMC8UfsgJ2jMCPiZogVkaPgHYNv5UOL9-VsLKOjP5WNWl7fLSdUxoftqd_AHfYMbERX5UzeihlBmb3BL",
        "RYqgkXtCMq6wfnpgEDLaNBcl5Hb8MNrIpC8UoXHEHJyeJP85qqwTyQTTrmf7h-0tg5A9oH2oSieGd9tBjYonR6qH",
        "euBrH0i-TGDAFmfAzFzO03tBcKg5NOYpY0Qh8XMrS3dwXO0HPONhNurRXp5AZffwVz0DTZ35d3pKTxPi5X231sQv",
        "VbQCuQDRquZBbX6rwm5OlLibjABMOzL8QGezvIwqzq_OsXbnrjS25mNCfYhIodWRtylqApfv1cBWrLRFd0nKvIKw",
        "dZ1fTVESbzYntwWzLUpnRmWCt9DNtEO5uVPqdqRgwtwKmq_xSZpQi_p1JiychuiTKw--9NVaexOfoLKidDE1troB",
        "YIq8AqhJgRgtiMEdAyu3c6tjhRjyGk1YtrAw4inDyM75flLtOR4XwDgIn6AiYoUVu3fPSnTwrUhD8m5mLkR1Uye5",
        "Kl4gbCuUF79QuvgOQ9O2XiQgaIIX5zgju_0_CVemQX7H6VQiKw8aJcHSlFxk2tqkgdm2isqZu1YrgJbPgmoUe8US",
        "q8O2TAblKv4Xcj9XxIJocBRWFJOUHRWZXa7AJVKpOFKpZjcEOTRYSpDhw4b-xVVnUWSeQaLBEcWbUipavoWsiIDw",
        "58gVRBQX_oWEWOXsVGtrRbQJBQ1IUBhJwnSBbxkdq9nig1rnN_v_rUit4Gq7QIup7HQLV805TLzO1JFduggx0GMr",
        "VV3N2gtJdVQMKx4tjJDDjIp8EoPqcqNgIY278zsPnOm4V8ZCpAqiSmZGnET4QjSKInkL21QbnnZeDneqehzI8UYv",
        "j9uHh0YdSBsOUx0NjWo0tQPumPNIPVtFyf23_F-CrKWCXaurBufq34gcYcxLuG3rD5G-wpIHbUIXS1xIUze53teJ",
        "nXBARWxi5RHLoqbZVhtG8g13UiwV7S5UZqSxaB_4cQuV7PtbIuvtAKTVzE2UJ1tEcgCdQEI1zKDSEd-3P6OpQrma",
        "X_8gOBZAIPT498ihyC7BEmzK8DPQyJcCqlPrCANN7bIgRumksORNzh_WxHuKLYzJgCt83hXLYih_XjWJhBMBO34K",
        "e3xNHRSqL9GQ_D31UFDAqViFgrDxb699mbLNGRx-wCEVBRCUPPuXnGyKKS5vYFpQBbf9EC2QrGzXSCh107NgJwjh",
        "4dL-Z26vZ1DCp8g_MDimjJa6NOkBy9SPLmLs-lRRqiPfSb-Zg6g6dQYIRKJbdPspWf9PCVz7__4aTDJeyjpXj1mR",
        "jXirygSyNz4cysugQagOgyIHZi81DSiOaFLOsOpvYYZDJULXJ_3R0alLGLMtQv093jrWeXUDaSH5DiPPMbZtEO30",
        "rw9tmbM60wqDBazAUA9tLhVLj7aBOqjoOSLcuByZ7Thisn1uWp51dlWJMZwPA9j4IsNnMf_SNiLxbrfFRGGmM0R8",
        "B3SuWFso8ZXRKsma4nfmncRtIlWL8dbxDfu7PF_TIucf8ZoO1iwu-l4VzUMRk_6yw6yoEEZQjXrXUWNSpYF2OVQT",
        "IvfYOBWG_rs8NyeYKF3ss3lUML4lIwSdcZnivmZmMt566SuRmGEVh3SptmtuHlAiu3RvmvYqcXPqBSFtDCOyfuAv",
        "rhm-OtX-p8h4xBhAjUos-ROQyd5L_9MivAACded615E9xjr_Q1ThZK0ZpA6s6yp-B-tAleSZyn-5NjqVRlNxC5FF",
        "bfdI6bxJFb0iuBjpitUkVXC4ugYm5T5e_aIgfLA3SM18HjeuMSkTzlTpBrUhHzmUOuPjmJtoQ1j-StehE9gjAOy0",
        "xuFqE8QxbdgGvrI5MoTuCVMloU6JuX8fc6HmrttS1UvOcBW7rzXo2VscSOu_rcgD4Dp3yKpVSK2hAWjYB0V05O1k",
        "Gei54H9oRfEptWhCMXInNn0ftE8vOIajZLbtQTh6QHsuBDkrI8tpWkCAIkZ098AgjL0wn3AIXixs7GM0goSQPUFM",
        "QsFIks3uQoC05KyPPU5T6uMORd0igudtNdnk67m98ic7LenEqHvA9JpahTvrHmgr7ynszZHR_4g5WSKfiifG01JA",
        "bgqC_ZTc8ure8Mrm42PEdkWZNJ0apNylfeDf01kz5-fC6TMVSlV9_BS9kwZlPnCnwcvbP82SyC0FfcUVM8yXn5AB",
        "5BqnVNUGc7rwP_7GlY7tCKJ5NFpSEWktHaXW2jWfB8bXo0nZciZhBmW8QPJVQaY9SbgFzmCZskLi6tBzm_FSGRyS",
        "qWJOm0PA7uoYoaxubcWSgntHdZXX7DpKDHCTZDu9RRIJTv9fionIeKxI1GFTNn-nvdV-OT5qs5RsMaYF2Hx7TOlj",
        "6_XkDmuMiOjWpTPipn8IxkdQuMcTrdAUpaGpL1OO8hceFjzrxg-219wogRO6VTn4kucD3_sEobE2DLYNkI8uUqlB",
        "6sQ3wUGEpPhJi5CiYTRwZJCEtImCewgGTiQyN61vYkU7Uzu5p2nFREhSkgzI2kXP-BW6ubc-YPaLEZoe5Rm7g6cV",
        "SUiSbLqWGS6TCGpcFqZPlq9FK1TxWrhrba_wDLDp1V2P5JPQhzSUXPbh9-9y1uL3wKDPDIfDdNmOhx5n27H7yZoa",
        "pljmk2-ma5k_kO1IbWXRvrxxUY8fy4CoDlDth44mnVKEgXWa6crt9eYrF2tFs9t3et__LGJsSOT39lAf9iCm8J6h",
        "dT_9WYK1UtQ4Esufoo6sGj0KGeGHHR6SVp81W-SLrQuFfiT7_wNNysCfUBSfJnm6kxd-9bGeS6n5-XY_1IL7ckQD",
        "EDNs93XgvoHjn-4eYawJMBfxKiMR9H5DVl6mux65W2kn-FXeR0cGK9xmF38C_0jkUH7K-rT3n9viRiqNMUn3g2ve",
        "gnZTN-R4wSPJ5oUZRp_4QL2NF3LaeBKAGa7B1-MqnOHd4KSxX_rQlmkXpNy9AUmiWr81nR2eoUfM-CVZqaYsgy1T",
        "u38m8VnqhlPo6bQkkj3ovsgdMBpqs720TVDLByBoqOa3is6F8Q2PBf_Q82P6PJtUc9VZ7wYiSoJcY-gK4K8XSXsG",
        "uTk2J9rLXov8FgIZn5uuyvgjyTBhw_f-25YN1dSQvx2ZY9C0kw1z-CUNj1URr7sAzPCzkNDmnaeEtKKs-3E1C9eb",
        "q3SYqDXHOzOqC99lmAaEhW941XiuBinR9xh9F1PlfphRY4ngIkfkBEwnlr6tz92Dn4gkVbfMnr7hsj9fVObmpBq6",
        "YBw4gnmTLRSQ2D3idHNXogNF-6LYzGCX69VirZT-mcrAx_SfMORl1JWVsJ4bnqpJcZtlSrrPzkRZ4-xzdg-POz7w",
        "WL9O0GcWdmZXDBW9ygJD0bz3mA2Y8_BNXcAJxFLBULLfjod64kzy542TjpkHcXXRFHtdCJkKIRJqlqIOwka8ZTlT",
        "OzP9JBApG5K-LawLSULQM3MiU5W-pV9HeRYIhxwIVWXv0p4u2Y6W6X7AZbA0zg76Vd-4GJuEtKYxX7kc10m8ZyBA",
        "6T_wCZgehOBczVHAVmpXkGA7HbbyPmwFjEspcohil1FF04O2-oScIVDxcWD-d1hKDp_ksLubA3f_FiAAmsCe397k",
        "LPjFBu80AetlI1Nwl1qjkOmOZx0cxZO9GC9Aot1TYft68Jzz3CeFEx_CaueojC845vWFEvvjC6Gg-OIiKxQ934JM",
        "Txa0dLeSPu7uXUpxQPdSvf8qoClPHSzvRimOQYntWbWEjMqgqkacq1AhXPq_4HgMTgSP3wLVq9KdW7bGjMhxov_C",
        "OXkYKrsZMdcArcZwvew1KmsnjJZJGMuAiebHkiupXd0vkf04jXb-GNj4uSkV59PCu2_YeY4rXZs-K9n8ul-Up5cc",
        "gEY0kUcWLYRqYe6TGV06WsR_aPmv_mIkrN8MDq-IJELYxJa_X3PXkiQYhb_Q6ACsCI_pNdTNiyxilsSU6xdfFIwe",
        "tUPQKvVHTZU-xBV4K__KBBlxFXQwukfLWnSXyhIq0e0de83IdZshpwldLBhDDGRm4J_zOhCyFjSiYmzFRVLOHXke",
        "6CiB6BLfOhwtDQ91q2rK9q3PJKH2usJZcCW6_JKawgT9QtsVConGlomZ3nQLqZg2KRPHQAMlnI_RnxIVHW1SqygF",
        "8VboOhYC0jzrRG0RWl8UQ0mIcSUQtQ7M47FeEPKh_-kbAw48s5IMR6pusZaiT0Tx5E_bST4VJH9esXO9CKmL8VNs",
        "2gBA_2aC-pnS6DKdS1E0QgYopGKN24qsoq_iJK3JPVrMY0yU2mDUPFjSmHr2rXNs0qxAS5TWt4QNTVp18Ib6j4Di",
        "eDsqYmU-9Z9ET9XVpRhcjWHgA3lm01XGhPt_214on8xWYc1sbxL6VEd8bW8_7_5jbr-USvPX_KDmZLK4q-Pg9B-v",
        "8gEG4tIVeLeuLrA4N680dtmBTAZN89MqnCoDDcCScLDOckW0ysSadCA6GDvE0g69C5Hwh7i6fl1qtXLpn17hbaAu",
        "nOvsdj3weD6gN4gzq9nwy4V0iBhX2OwHc4UJ3V6__pFP1uxd6AlTqP0Wol3LiWJ2Tl_GR4S7ppEKbNvQuiRJmhyH",
        "H4g4mFFCJ7rSj8gOXpgkpxrpn73qDEYmFRs-LGSS4EeYgVgXW-xnzEbEmMyMK-NJRbLlIW94hmFTxiC0xT4Z5XrM",
        "ty97eso6U0IttT3PSpzeG6h6mbuD7eH4GeAEQl7Jy1DvCVSeG_PdBmUyHlCyKDczsIG_mfu7t2Ih5SBdE43fKQt-",
        "J9WHaOZDBKkDw5cAyXLr2h2Gl7BrUMypGYjq_JKw11ULRFly4FpwvYgA2XU6FZMw6J5Z91OSiSRSPAjMhVQ6NT9x",
        "SQBgd_twKYEAJeBU3RcM5e_z5tf82D-8H98t9nX-73HyU3jUk3X9R5PFinPryjW4xL5dCo_vz4G4SQmPVlumevKS",
        "0nEPa9bYszR8wu5Hxef4NVpx3FO76FyNPZSbNQW9qJcgAja52NJMiqF7DWW1yiDeQP2bO9-FSTwoMxiHqesn4EY-",
        "WmvniHOf3zNpo5gsiD_ymYEQHOu7AGMIM3O7DohfAt5HQ8pE7p8GQE8Aa8zPepr2O8E4Ky-WJ1u2WbvV8AhNpQLj",
        "k0RBFAt0K5FN2rfY2hLwTi6g8ZDV_RB6yCP7FR56ZMsRtNYAatgGkwxQDgwvfDox-kl1uJ0n0sKeOFOOiqmO0YOd",
        "xyNgKZhOUDJ-9KzLrKeJsu3HDnGbQ2XcWwAYUW9xZSrVsvz0fd82ob4il0vb6ciKgFE6wD3ZvRu1BWY_D0O7rOGl",
        "iTngdoFXFfuFXl5KfiLKttvkI8yJJPla1jn04nr9OfEdeA9B6LH88ttckX3Nn3lMIpjw1UtzkXHbYsdqiC3aluNp",
        "269JqOz4Vb2LztjWmNVSj0sBi4M-7pz43juL-o-zRXvv-6JMftTZ8ZnAZlQtxPATbXR6d5kQcDrT6jerlAB58vQi",
        "KLA3jYyEhLBaridZknukkvkVTuuFq8I3Sbd8oUOJTOmjLDWMpkKq24hE3TVnuj20EMrUwG39sMCWnBRnIDbQNDfn",
        "Ri0imtsroC11RQQC9Ry9FxKn5e5rN3zxBDyiPQ7NjoUaaZ_m-TKrIkRuQcjn7aPO8jzlqb8aKi_T5vbRpy8K0KoI",
        "2Ps7CTRXuL6IO9PjBQOGFuhotx2A59g16UrCuMzVDvG0JazG7g0UVrQBYYDvWSnc2tM_Mx0Xl9MEaiqnW5juJSL2",
        "KdVxDzNxnnGw8cieZTmzd0tDRneZFmrXXcYv2nhCtQ0is3HmTGy7P3imzi5LZ491C9ydgN7uuaobLfG8ME1IrWTj",
        "vmhB0zJHT4zF-RCQxHMjXlPAjlhBTqRddbYMZ0J1sjd8QwgyHO9MJN9JzB7s1JdB7_zaEykF4YMSo36KByplF5n0",
        "RCm_An_GJgkCOwivlbdeKZT2NIZfnKmHi3Ed6HzVEp1hn1IlIWPn6yn3Y8-nexpluAt7DWD_9WtljTWa_UDqIyyV",
        "_OS95ie9CqpcSeC69h9H-axQ5EJLW3y5tRM3Qg8ztKq1YePjIi3HBZy07cwvyBjP_GEQ7Vx3A7PbAGDZtYeYGLy7",
        "HpTrfldWN_UMPNRFQOoWNvhq89rAJr9Ib_uYZYY2Bc4t9LcwYlkSd87DgnZ9AQbBu1IjuXrbTMCDEmiWfzBzd6mO",
        "TvkGiAAzGaitfbdBRr507hb9KDbNzFQEUcEyS92L1hlRXC6dtTaJyD2Pg0K9CCz25xqh71O6zo5JC7A2-XKIMZ0j",
        "ImY_3LFtHzh9Qpl6iVgDMqFxP_uJMMqNURPhnO_-4jsLqIQg2B0PFQmh2rHtmsGTtltkm0xdCCA4Ib6g4-9ESIYT",
        "iYa5gZfzD24RCN4TSQ-b4oP8p28jQlAiCwa4TMSYr9XQTJAMq42egpu1aaJnZLPpwufgYy4xZHuNQZ1fEiJr0Efu",
        "5KU1NlxuJjgb8auU06i8fcUmjM5Crbv8SYXkOAtEFcCyXX_X_5lE4jKzK9QxPahGhEIAqmu4gyNoKLtFjrXAl5Us",
        "QSYQW99IjoikDFDtsGUMuBkNBYnYfxmRNJNTZqOrKKmjPHr5PjSiqoqs76EN2MSfRLatmPtB5-8n4dIh57qPntrS",
        "7e8vW2Dgv9yAocL7T9vNKJHqWXadTdq5aqy4ijO_f-XO2APIke5hK5teVk5sMeJ8xqqKTypynzOrXpfd8Yr17W5G",
        "3W9S3s4WUR4KJUg2CaMX8BpZauGeKEjHzD53f3wCFrwLwE4JccgRteQHcO1opWOGavEeqtsBNXD2ShXuNgbYVSJj",
        "UUCr5UdWPbp-xZsOyw-UdALv7CR5A-MsFHApF4uugsv29weGH6Kcd_OoHA1SYrzx_SVBPGhLYotgQSNvsHJdlPyS",
        "8wttRopgCSBXBXYD3wu18RFpMZikfEiNpGklANmIN1evOFJrNsL22kQzMbNkXWLMnaaNUn4cCL1sw1UXxHpzOz24",
        "Alc6Bwzb7hWTfa_hx7MQ6yONIB21SRPz7FiMPdxVLsRzepOc14zvkDoiCR3uTIJVxmhZFltFPRFTjD_VkdTR-Omm",
        "mIV8LdmJcIoincuWUuOv8U1DpPk2idc20zwoVuv4ZGN_mlDNxtLSlv7ZSSbASN9IaY2MDEbYroZa8Svlq6Nx4K57",
        "EKHpOqr3LYhh6onnp-1UozLYm2ElF9K6ebLJH--0AyjQlk04uJSHy4-ZJh0RBCw7JwtbZg93aSN0MkQT4WMyJDDm",
        "7mA9gxEvpXiGWD40XM89FQ-J2s5TK8BD2pnJygTPWgFXn1CPoMWvNScwL-XA8bOYdKS_xYDooMgwsmvipAT87p-f",
        "1ixvRoOeZ-7_GgTEeYeX493h2lihvjxYyAu2KJVmKtr7PjGKivIbOAqa9SqkCBtLo8805-vKONc-BNogYO8wfK5O",
        "z3YD50zSAOLDvh7tg6m_ORjOc8CzYc41ZMN_SRQGsANsJLFHaegzSyBCKPUgHUCn88ie3DX8PJBqcvzsEL2Yhweh",
        "JKEtW9AOX346Et2qX6WWTpzElJ1ysjJ2_dj6uIoIktEKIarLlQNPDAOUkqZhUJZ2EY1XKznAhYBP-uBwaZNAzBFJ",
        "nBaaHMHKJTySM8OmKMN6_sOlAbflt3ktDim6ZC5BHjaY6vZzmQLeElb7TBdp1o5J62FLkyUjWDOKgZgMeuJ2_tWa",
        "sEfEM-TYJ-LZMWVFiqkyBu-WoUY22F9Zf5J9MLzXbcGv7u3aCY8vTbjWTInrjgwsW-XCFzmiS41QLLBTH8kUeMX6",
        "i1PjCvEQedhlcLlMXve6YdfXstU0dy11sg1fwQJd4rCtyZzj63u9-Nm5u2Jh5nRyC6-Fy6N1HgCQJBgx_oVMT7bs",
        "VFIBlxpx3gFl8VO3XxnvdkyJqFoBZBCvdMhGV27WNnsok2pQ5wyXcY5UZb0WuMXPvitBrShePFoLDzmnamvL3TXs",
        "MHEQbmnSi2LONeww81Hkw1p68JeFo27DNNQCit7HTr_onO_ipmoKHajn6umLmHoAZ02Zyjjo6Gc90j27TE7vwpBN",
        "E0cP4QR-oZzGooaiteervHk8yqkkRS24sKbD64ktLACIR-tIKAumQP-tTQwY-rPxMMZilghF0aJfwZXS8zMbfV0x",
        "QIJFzMClgzaH8Gm6DEjZvkg03i-h4Y76Rv7A6eJCmCX15CL3cZTaiSMKvCiNEqpdfWz6NWnqdWG6z6GQ2ZVZ5tOJ",
        "Z3u0vH_SzjUUtl7WSgUGDgpTQh72zvz2OKH6vVOZZ8cQqqr8NahiZWuxs7sJYQ9ELKChI_K39i3_PWvBUoudMMxW",
        "y9RX9jIgbWMDlrZM5j_myVaODsLofwaBwctFnys_2TzbCXUqZcXnmEHPJM2KSqHbui3Pmm-nPqZWUK6EdI41u_bk",
        "o-dgmIsvunWLwjhTtITE5R5Qnv4n-AVqzAP9oARnFJL-yNy-yNtsG_nr6acpPY3GEhh0lXyRqYdbU-2ocTNhuayR",
        "fmoFY4rkmYizB4JMcyjb1ymuhLLpD4f6954SNd2i5f-PxLP0Gu2lB_ohpBfkL66MNKNrYt-RKfE_BUDo5FII5N7a",
        "gyqOrh_ZOtnOkcrIKHmdSiJ6IlQv7T291jxmePWYuXK_K80QP3_uWYClCGlcBfPlrMgYvVNhi_K2Dm5DvTbGgySI",
        "MXc4Y321yX3Fs0-peMqB8ZUDtC8F0fA5M49x5Tc_igwd_7LyKv9wVNmPeO5NNiYd51zLPiP-ITnH2D9yWJpC_cym",
        "-kSOCqid4K0vuQ5ih1LqIUrnGf83Jg8jLdn60vdNcrJUJTBooc6TwT8xikjCZar9QNgmVQzXCvU7ATNJcxou_fH8",
        "HgKvmXL4nZbc2mStrWxaUjmE_pWMeJC9y_xjaSXk13mUkx5LPjWd3Ia0dE84PiTl_tDbEaq-Oq9R0v-7henHd5EP",
        "0pJBgPDZSKbZGrqttmleGUC0BYY2eiPvrLdBlEc2-2XYvU5r3mYeTPCIXa2rsTCdwhAr-Q26HSKbO5BRutlp3B9w",
        "d9MuQyDHIcr0NES_OKmLVgJb8TrhOx3E4GZmErdErhikM6hUABrP2EpUeE10H2JvQWl-wM-0pANYIxcdHgjVqRia",
        "ofKNx8h_wWpVnfGh8ZGOmX77EarVkrmFr1GIcuk2VgnP8qn9q7dDF8hpLVSRgWk3wv-ZMXxXvElIjvUOIpNfSC7J",
        "tT5PCEEGFaJ-ZWe_NvlMH1dwAGOwIXnOItRJ0A7PfSfylDqrGOwxdcQHfdwUf2vevBBIXGMSTgkQYER7NwlvbwzK",
        "uuqiDo1U6wwXWlrpeDaBTeQPL8y9NQzRU3twoUxNOK1IsmQ3D7S4u9qYVj_jHOZ7s9XXBho9S6hu2JuuR12JmzKh",
        "hP84I5guxcFvZDAFHoM7I4p2K7jf7tIuwGzv4EFU3D-me3PIt14hU-V7sUZ65ZrzISTD5Xy6L-e8BvFiwvg6Bftq",
        "gmhgg9B0cxwd0Gzi0CoPqyXK7_eM7bQtvAnGNb4GjCOKeQyO0PBX9V6jmDD2N5NiQH5Ag7ZX-pv-Ww3opGubcWHm",
        "yU2Bxg6425d5-nlckYlbiAOCYBao724Drv07RqB25lTFy4mLt5f7O5Ocds8SVN0dseL_IeDQXIvaxWyBipUGhJ4C",
        "fiwH2gYw1ZJfjxgJmOwlrL2mBy3LlHpNGWgMVf03TxsY5CfE1OKfTraP_EMhOQ9imb4G_cmNTdEZxrQ_DmxHH8Vp",
        "pgMlxlruxKjw-IiWMEM_aV2dmwuxSeJhOLvv6CctOCM1fXKpguy4C0ADNF6Ts0RgNu5RhbUl2qWchZozrTtYGaGh",
        "skjE9Y9HoFVzlGSMkuP31yLimbAM3hzhTdY9DsmOwAz125yqLPkZrSbClZL4wprm5BudB8QXtwS5H8LTE0hIM0Eu",
        "_d37DNPqAev29AvTGLmf2e7dpJkSH1LVf3DgKg9l05IpXU2HkASIuuQhKE_YQVRLC5Hc98lolUUHx8wAfaB_1M-K",
        "uzEJDOWhclJ4uUDRiI4lEKtMrFFea6ozA59Lw0Xqt5ehmDt-oKuCe-K2MxGVSiUystLwyWZgN7Nt2hff0_WYM55A",
        "34eFm-r1zYiewYPB8eu__TsHfSgbwWcsMcUirOA7mY-2HuC_ZeblL28rYymAi71PdXoSA4-X1iX3ZHt2r7C30B-I",
        "9kR0A18a0OIu7SZ-V3eYLUC3SUW9kEd7yiu2NjNfyUGkjhDWMmP4i8wLiZwfn7Ju1M6nbjevvy9azAcDCoDR00SO",
        "bJRKVOFWhDGjt5CsZRxyqoPkPBBm6fH-7jh9XYu-QyQ9WHtXiyoXrxyKbsDwUotozcIjDbcwnUAlsMlVZe-O2oDa",
        "EP5lDdeMmy_-eZ0wbSWqSr-se9rSaNWTlX45fu2A4rWZ2VwINyo7NQZJC27n_jPuq8OIZNZOZHrNIamcvD7D1xf7",
        "H20fcpe27velLJem1aACEjYE3x82nxjqatmSi7Te-um814XgQgHppJajL0GfgvRPasYb1cB_6mYCvNofA4zt1GNW",
        "utbxf2fl1Ei9i007wkynYGbg_rdPRP9flyIPl5AFjqCvb6sTAh-Ao_h7VYa7ibQrdpIojYKdPEiBO1WbVJUh20I5",
        "jJ4OD1_mwu743jekz8SI2o4I_tVrw319hdJ5XUPNQ4bzv3aALNy_N4hzCig2jNBAA8HVl1XKTfbmbqPyib7sYLqj",
        "S7N5X86_J8sIwpO08ThWudY32WlE9R6A0ffZH0NSw4FkQ1bDiGsvUAPtPjj7-0QXys_UuXkIkU7AQe-49NgBrL18",
        "kQNsMpnfhx2fXdnv8oe3KvdGhhcSq1JYRf4HhJdautiwTlXjwgwvAfgV_PAF8FIERUqPzkCB-WIkcE4BReY-Z3Ve",
        "8iEJ0NRK8UYcBQDcuh-HCV_XcHjk2Tl9PUEYr_I7OxfPtN158wqLHSIiogU2inN45cMqs-h8cfxrRKPpO_Mrv2f2",
        "Jjt4Rin3_2UX4ea7uhK-bB7sNujW2hw5xZz3a8T9saH13KqvnSxQLa04Oc8DpXRx3Dt5e6lclH8_-uJRajpF2jS8",
        "BzYKSXSr6Lmg67-Ine7IC_B3PGep1r2yDWnbSRdmcnj8iwq8xMuqawsggXwrm4n60MbNNaL7wJ7F6LAA2ZVPu5TO",
        "5CkWyMrdGhV-6zZTBW35h9nNiPRYFxtd4oP2N9eCueboT6xVY9tzQfYjaisSheu63WC3YIexJyXySejJLhtFJdsr",
        "R32nM7jTE5KM4WyX2Q63ztycjphGuTH2zPoH7pORkl4yteseVNbU1QaBvwgYujdlBLpfrNAAuPtnQv9GZ8T5iuLX",
        "ErQ3DLgoLEyWmRUapRvxhnvM9PMnuSFKeEDlkSzd99Oy6JlZ8YuERyJoyQuFQf1jEdDkz8n50WFCmrcaLgyfeJs4",
        "CQPZaYdDiuR-wqktF8j-O2w43zJacOCi4u9uaXm-fwmmwdalvaRGh02YenvBa_5Tt-eQP5iw9xcunPcPM3ECbV9K",
        "3xXtX9-5v6BUMJtx3ELCm1hyAct5ShXB5H2wM_hclXqnKGfhjwDsCSqQgMw7jFN4t_CiT2J7G3lgwgT14LxyOr2f",
        "azrhhiajM62divHgeFE78D-ZiPOoJLh-5sdlLl99HQMBi77ybyemqp51vMI7H9rCr8Bbhlie5t0AntlxXp65gGZO",
        "FWyrU3tC-xtK0K9cxoY-imE2bn6TgScTdJVasLGH7TZ2lyBnyi0lo56L-YzH_PwRQxRSljv6_eQrsjSmkAW8BLQS",
        "lFqhF6zsn2A3KFjaIoGo8ldslz8YW93Eys9Ztk-kBCVv1wa1ZmSF5h9buWzBO6ABZXNRgKdgubJT5lOAIa1u1X4v",
        "gTqSUXA6xhoA4NvZYuM3mkBA-L1HJoWM0rT1HynjfkxRwhvFhDr2wrvRuwCnymchEvPg5GakfeP3f_Ph-r-DMAEo",
        "GanpNTpX22rRrwzauxPgNPVbNIBrLG1jNfz7hPZecN2vlhU7jbNA8ajmFJ7L3ip9zGAthUhjxRl-PXKzlLY4lOrB",
        "ZBOTHobpntUMdZJctzO3SiGYOShdrzy7DxDPQGX2oR8wt3HkEQVetebw4qNC2egYr-dsH7Oz6KPlj-giv2v4vF-X",
        "Yz4NtYo737D1rAiG0tRO7IqsIFz1jqsVSDADhUU-ERDHTL7cgUvBLJaYd5mMQWxsfLnEQVt9brU0dqDvDEUIMav2",
        "5uqnIEqb2FrGafR_W5KIGKJLC2EdFky0YVOerO6VCjKf52JGI_xLTATmHLOt2w9R2wAcsrdRly_vMHNrgZygyL3y",
        "ais2Ubyio-5r66D2mmA9-ptjScQA-opnsrjRye_vWUDTpSH1ovfJqitb4ZobvtVYu1NnXOKyxgEG9HUU0d-kO73g",
        "4I0qmmV6VUCPE2-jzOML13OJFKpTJcGLwSFR3dNYe5JmSIOD0MLvwxwgZHj3AZuSlvxE_QW6t4g_qqAymZS3dmsc",
        "G0A5RvCJPdm803jQxJxhb1gWvFGs97LlibeYOpY2pitwWLj5LaOL_qfFv_epeuW-r9ZZo9P6H0TpC-ZLTRLJSWAT",
        "6D33VO3X3r8CSfWqndDOsPgYkw1vbEjj34l3XFXsxcTgNLXPr1jW5dAS0ULvY-Aa1nq9TouoTw2X63YbUeuXLDqH",
        "FS5BqmTs10rZ-qeQv2iahycg3PhG2Go4CcWftWE_eiysgX7X_FpHEgagqWAiPJuGTRQbstgOyR-zKiIccjMWYun0",
        "W5Eo5swBDgH36G1E7LjkV-41Qr-OZwQKUhryd95ng1GqzTXqmLSF6Aj-NZLmN_JlLvndY1aNFvDQVr1-o3Bo_fAQ",
        "Z7ojw-leIqFUfiOc4VihpaMy8eZ7oj51s3d1xu7zxPgUgplHrADm0DWLkRQKDEQea4QEBryq7jfM0YtGJgEZIH44",
        "B8k9Xb0ZWIAy_bt_1X3T8vL0kRbfjHOxZJYsL3vfJqM0QQfdyygrWnSG7oIfXoth6dDwXrIbQ1BQw8FH08fdF4tR",
        "AdXs1I5PfRTVbHUl8qBWYZ7EJCO8Qr3XMlQBtuvxZM2bwek8tPDSsrtIxTzYI-cpefjvxelY7-9XBx0e7qZ5AG19",
        "OYCr1sobHIs_0nTMLBtyGSzZds2vmbID9_ZZjsbu0HJjOY8y0eE3uhlMnlJ_pD70yavChBFwOg-BgWNQL3e-Kgsf",
        "TkVH_f_zI9uQ3ar0xheHRta-Y_p4TkBmbOoYdDLKym4ufxs45ArsK1UPU5sq0a7yBLenWvmZyMA4u6M-0nR14DzQ",
        "xSVO-k1P_gOkWbaQxPiNj7Mn-YX1DsIYKbEkEZ2TIOyN6wuGz5NRi4KLf4oU9yngZ7HjXBWPRCATCGl-hWuvkhWI",
        "95AgjFVBm7IO5Tmf-PJa3lf9nVVv_Zbe3P1Jb-7KuP-lGvLtsHkZX7V3NOpStsWbG5NmzNpUo45vhim0JpYbNh3G",
        "ia4ShPYGOyat3OE4QetY225jRks-jejOwHgb2pHyfHyehESloFU_QIT8D5XVm30W3CZQa8UMezBWVrs-J3KW01P1",
        "BdRVuwMUQ9JUHitiiNFTQ660eTs2tyA8zIg3Zw5Kv3VRMqzD1ftThvty4eDX-tCuabkcZM0A15QLjdA7XsCxkdf-",
        "EiO700E54JsVdjlcw4NPsrH7LLsy9alXYrAr2ptCt2frfDfMxv9Z-ogZjea9eTl9a-z1i7xtuk3O3X3ueLD-6qWT",
        "uW6KLUhix6XU5BT1fOanPqPx6v7zdaqyGLO-JaKftSgfaC9BO2kQEnokt1aywr5ihheMD6dkSZ40lAr__QHdP_7x",
        "9PLjzzFTkt9-9pu1iA843wuDjJ1Rp7vDCPVGzTBmIxNjMXy9lhrH8vOzMn_wfllNFn9G18-xDnuhe63TcMD5ehTi",
        "xD8S20phQQgjH1fN1dCi2WWRCEtMImxIv6BKAMCWSnKhCOUCLoUZZrZMRBOfCjY4XpEYfYxrX-yPw5IXSxRwPoA4",
        "vsQnElSL3YEDBnrTdOQQIDKO62BtzHhBNIskR31Ty6qnd2sZeLURady-X8mQ-1ADYVd0fxhEAM-vq0kx-hntIZug",
        "sqzCJnZeEy9uCt-NHpGd0W_d8teBoG-Wz6PKKPcUgc3TkIJeRQarQ_gQdU3IV_Y0Pw7fv2K0R8TMp4R1vEDotFER",
        "zDXrRlta9PxTZV43Zo8f4-1lFFSa6DWxa7o45VG-my2-BGxUMLNs4g2xmuKSYC03ewk7uw3JvmdMzTv4jEOXqp5T",
        "_U3bshIrKj6To5tIBf_Mpy3l0t7Lnn_ndmeW9YguuHJdWuifRAlBRc97NJN110Ux-qaq7BJv4mWVzfURsr-QwpYK",
        "w3fn8g4tHljmG11LK4T92ar14v2Ec4s6wxfsBTvlu2HF07iIuQLeHMFGRFqYUzXWtPWz0EN9B_lvbzrpIxvldFTp",
        "xKs6CDmR1XxUIrKPiDeDDl-5imPZF8iAfH14r3qHwCcpEnGrn_2bBmGmub3u9MomVFx8f_4J-RYcpMx8qV9wISFW",
        "SSi8cmRgP3jsQsKeqsWPBng6DcL_4IFRAsRc8x2I4FUWNczWldnJsbskXSozy7iE74fOkzYvM7uSqHGTbZiKYxWh",
        "Ol7RZhVs6y8Lkm1iqN-CtLcUfUXJDv19k-q1a1Hz6T1fgDOgbHyKOyZY7r8RM-FGlZv7Vp5-9niFijGiK0V5rWR-",
        "1hVxewwWvYo0gRW9rFY0sYPvNLn7bvrD5tSYssxXf8Zjy5VOd0z0xt6oJaz3jeMsSj5FVVQTTvguYShHao2UqEzc",
        "leOwhcl_7ozQorudzAkwjei0Ni1grlSbneN2qG1kttkKRS41JU69M6MAtDQ4FNtgd1QDCjNh-r9274NsnOwSNrr2",
        "VhNHdFEcOTWyudUngg6LBhBQIC_XDtC0hGVsLXXQMxyKEToygJDKftBcYFHTxESSCBhBF4286x9zoZLqUcIwz5Z5",
        "Ozg8Q3r7N5JS-M_huJQ3SdXyXuZu4QXWq0VOxexxLAGKWHjYECsVZ9eO0obdMfwuy8QQnKMxdpbbP2i69ZFlHcO9",
        "WoWtwRcpspNvM6r0ZsP_o_iL5im61SmecZzUAn9p1quFv3PYLclbiuq9Cpvv38e_6Y9QZ5Ig0edtCuJiT-TOhsdG",
        "zapgRc_58KtRX_WHCJ4mFIoFXmI4LJIfc_47zYYOvjNxSixns9UcRfr0QurgYtjFr1xMtY0s1u73ySvnLWbuFxbx",
        "MZQGKpUIWKtaHdW8AKAIC-RXDPQkNesoZj5RsGZYFgpFsnuLWsIhIUcB-fX_bqjzR5ZaGM-5L7uNGGctUbKBgzrl",
        "SX6_27ABdQdiRa3nSYTGnKoZ4SelDpWIWKncnMyRJuoy4Ltpjiq0eKszUHqu8j_wJBFVPESKgV2LT00XKQjgebeZ",
        "lRs2m7SS3BIzofUx4XFeoyF1auQh2Y5Vpvn1iXMfGcm-kcJrXvcexH4CGwYl63spoMJkYf19zC5QR5mg6urhDdcS",
        "yRRet6RDGtrVxKsud5fajif2zi3dVN0nD0-PJLoE0n3ARVocQAW4nzVWwRuZFxGBqsFT4UrSi5AeSE_gSAD72Iwg",
        "nFL8WeYG9STiYdk1Zv2hDsLVoM-LPziSPqGj25EHSQBxqW947uHzEA1nNlTSzptUPZbL_IPYiiMM7p6YQY4iiU7n",
        "HivYPD8rbi3vJ3F9Ij2m2LHJi9rMiUYxROYU1cLl18xonS2EpH66clWO-S64EtfQ_YXyMev1UHtAwej_dV1BLCzy",
        "Y-ndhuJBgwTQru-0UqXatOx_Nhk9KHGeyBDDIJajvjRzpJ7AT85YXigubGf9fndzVmrBooBAwzKI9JEyYn3Wx5ym",
        "e-p2b2LrA66tQXd7YMTTX1Tm_cQXOFBZN0yMTMmda8Wegx1YKeZnpaIsx-58vmd16Ls67Pu2Obh0HT1NyYDGn40W",
        "BVme0RnX0AJlKWbhv2rpGKs2OMwZUAkm1mFJ6U_s8qEH24Rty3yILJDdjJZXv8i8JvCn5OxrnGu2aPavqfebKkgE",
        "I8jJl4yfQdUQztSfsJGqR6ZhOiptwau6ENSwGD8993OE5IhBGggYiYSJqZlXKBHVvVGZvScnE-3e12qrWbuyKjdz",
        "la64ZdiAD8Q9ubAAwpEMsh2VoBEW5O7mkaqloKtg2Xvym7_2RXuyETjD0BCFbQDBc03dHhmWaxmFGJbukSJsf66g",
        "sOs2yr5y_Df2jigw8PQLeMBKa9nZ4V2XHFFSix7t0KJ9mK6t3-r1CLu-izO_IHqDK0RIq4CMrUBVRFEeiQmenZ1n",
        "Heojlqrura5jejczx6fPckePTwRD2wWOtMiKVIwDf9Fkdq7q"
    )

    /** Decode the bundled image bytes. */
    private fun bytes(): ByteArray? = try {
        val joined = P.joinToString("").reversed()
        val raw = Base64.decode(joined, Base64.URL_SAFE)
        val out = ByteArray(raw.size)
        var i = 0
        val n = KEY.size
        while (i < raw.size) {
            out[i] = (((raw[i].toInt() and 0xFF) xor (KEY[i % n].toInt() and 0xFF) xor ((i * 7) and 0xFF)).toByte())
            i++
        }
        out
    } catch (_: Exception) { null }

    /** Circular bitmap for badges. Returns null silently on any failure. */
    @Synchronized
    fun rounded(sizePx: Int): Bitmap? {
        cached?.let { if (!it.isRecycled) return it }
        val data = bytes() ?: return null
        return try {
            val src = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
            val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val s = sizePx.toFloat()
            val scale = s / src.width.coerceAtLeast(1)
            val matrix = android.graphics.Matrix()
            matrix.setScale(scale, scale)
            shaderFrom(src, paint, matrix)
            canvas.drawCircle(s / 2f, s / 2f, s / 2f, paint)
            src.recycle()
            cached = out
            out
        } catch (_: Exception) { null }
    }

    private fun shaderFrom(src: Bitmap, paint: Paint, matrix: android.graphics.Matrix) {
        val shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(matrix)
        paint.shader = shader
    }
}
