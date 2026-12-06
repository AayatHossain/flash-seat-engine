package com.flashseat.inventory.api;

import com.flashseat.inventory.scaling.SaleCalendar;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read by the autoscaler inside the cluster; the public gateway does not route /internal. */
@RestController
public class InternalScalingController {

    private final SaleCalendar calendar;

    public InternalScalingController(SaleCalendar calendar) {
        this.calendar = calendar;
    }

    @GetMapping("/internal/scaling/pre-scale")
    public PreScale preScale() {
        return new PreScale(calendar.podsWanted());
    }

    public record PreScale(int pods) {
    }
}
