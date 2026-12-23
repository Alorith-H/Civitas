package com.civitas.town;

/**
 * Offline R99 happiness formula checks. Pure arithmetic: no world, no RNG.
 */
public final class CitizenHappinessRegression {
    private CitizenHappinessRegression() {
    }

    public static void run() {
        int housedFedPaidSafe = CitizenHappiness.compute(true, 80, true, 0, true);
        assert housedFedPaidSafe == 100 : "housed fed paid safe expected 100, got " + housedFedPaidSafe;
        assert housedFedPaidSafe >= 90;

        int homelessHungryUnemployedUnsafe = CitizenHappiness.compute(false, 10, false, 0, false);
        assert homelessHungryUnemployedUnsafe == 5 : "worst expected 5, got " + homelessHungryUnemployedUnsafe;
        assert homelessHungryUnemployedUnsafe <= 50;

        int housed = CitizenHappiness.compute(true, 50, true, 0, false);
        int homeless = CitizenHappiness.compute(false, 50, true, 0, false);
        assert housed == 75 : "housed mid hunger expected 75, got " + housed;
        assert homeless == 45 : "homeless mid hunger expected 45, got " + homeless;
        assert housed - homeless == 30;

        int fed = CitizenHappiness.compute(true, 70, true, 0, false);
        int hungry = CitizenHappiness.compute(true, 29, true, 0, false);
        int mid = CitizenHappiness.compute(true, 50, true, 0, false);
        assert fed == 90 : "well-fed expected 90, got " + fed;
        assert hungry == 55 : "hungry expected 55, got " + hungry;
        assert mid == 75 : "mid hunger expected 75, got " + mid;

        int paid = CitizenHappiness.compute(true, 80, true, 0, false);
        int arrears = CitizenHappiness.compute(true, 80, true, 12, false);
        int unemployed = CitizenHappiness.compute(true, 80, false, 0, false);
        assert paid == 90 : "paid expected 90, got " + paid;
        assert arrears == 65 : "arrears expected 65, got " + arrears;
        assert unemployed == 70 : "unemployed expected 70, got " + unemployed;
        assert paid > unemployed && unemployed > arrears;

        int safetyOn = CitizenHappiness.compute(true, 80, true, 0, true);
        int safetyOff = CitizenHappiness.compute(true, 80, true, 0, false);
        assert safetyOn == 100 : "safety on expected 100, got " + safetyOn;
        assert safetyOff == 90 : "safety off expected 90, got " + safetyOff;

        assert CitizenHappiness.clamp(-20) == 0;
        assert CitizenHappiness.clamp(140) == 100;
        assert CitizenHappiness.compute(true, 100, true, 0, true) == 100;
        assert CitizenHappiness.compute(false, 0, false, 99, false) == 5;
        assert CitizenHappiness.compute(false, 0, false, 99, false) >= 0;
        assert CitizenHappiness.compute(false, 0, false, 99, false) <= 100;

        assert CitizenHappiness.wellFed(70);
        assert !CitizenHappiness.wellFed(69);
        assert CitizenHappiness.hungry(29);
        assert !CitizenHappiness.hungry(30);

        assert "繁荣".equals(CitizenHappiness.band(80));
        assert "稳定".equals(CitizenHappiness.band(60));
        assert "不满".equals(CitizenHappiness.band(40));
        assert "动荡".equals(CitizenHappiness.band(39));

        int afterClearArrears = CitizenHappiness.compute(true, 80, true, 0, true);
        int beforeClearArrears = CitizenHappiness.compute(true, 80, true, 8, true);
        assert afterClearArrears > beforeClearArrears;
        int afterFeed = CitizenHappiness.compute(false, 80, false, 0, true);
        int beforeFeed = CitizenHappiness.compute(false, 10, false, 0, true);
        assert afterFeed > beforeFeed;
        int afterHouse = CitizenHappiness.compute(true, 10, false, 0, true);
        int beforeHouse = CitizenHappiness.compute(false, 10, false, 0, true);
        assert afterHouse > beforeHouse;
    }
}
