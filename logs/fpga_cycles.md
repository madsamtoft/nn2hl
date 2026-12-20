# Execution cycles

## fpga_test_sweep_20261215_121507_edmXj0

### denoising_cnn

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 129377 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 129935 |
| 16 | true | 0 | 100 | 123959 |
| 16 | false | 1 | 100 | 130161 |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 126953 |
| 8 | true | 0 | 100 | 124903 |
| 8 | false | 1 | 100 | 130604 |
| 8 | false | 0 | 100 | 124911 |
| 4 | true | 1 | 100 | 187914 |
| 4 | true | 0 | 100 | 186465 |
| 4 | false | 1 | 100 | 187918 |
| 4 | false | 0 | 100 | 186469 |
| 2 | true | 1 | 100 | 315797 |
| 2 | true | 0 | 100 | 315009 |
| 2 | false | 1 | 100 | 316650 |
| 2 | false | 0 | 100 | 315011 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 564500 |
| 1 | false | 0 | 100 | 564500 |

### gan

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | error |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | error |
| 16 | true | 0 | 100 | error |
| 16 | false | 1 | 100 | error |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 168316 |
| 8 | true | 0 | 100 | 168308 |
| 8 | false | 1 | 100 | 168320 |
| 8 | false | 0 | 100 | 168308 |
| 4 | true | 1 | 100 | 336568 |
| 4 | true | 0 | 100 | 336560 |
| 4 | false | 1 | 100 | 336568 |
| 4 | false | 0 | 100 | 336560 |
| 2 | true | 1 | 100 | 673064 |
| 2 | true | 0 | 100 | 673064 |
| 2 | false | 1 | 100 | 836712 |
| 2 | false | 0 | 100 | 673064 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 1348496 |
| 1 | false | 0 | 100 | 1348496 |

### housing_mlp

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 174 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | 160 |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 157 |
| 16 | true | 0 | 100 | 117 |
| 16 | false | 1 | 100 | 173 |
| 16 | false | 0 | 100 | 117 |
| 8 | true | 1 | 100 | 180 |
| 8 | true | 0 | 100 | 174 |
| 8 | false | 1 | 100 | 183 |
| 8 | false | 0 | 100 | 174 |
| 4 | true | 1 | 100 | 294 |
| 4 | true | 0 | 100 | 288 |
| 4 | false | 1 | 100 | 294 |
| 4 | false | 0 | 100 | 288 |
| 2 | true | 1 | 100 | 516 |
| 2 | true | 0 | 100 | 516 |
| 2 | false | 1 | 100 | 568 |
| 2 | false | 0 | 100 | 516 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 991 |
| 1 | false | 0 | 100 | 991 |

### housing_mlp

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 183 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 194 |
| 16 | true | 0 | 100 | 177 |
| 16 | false | 1 | 100 | 197 |
| 16 | false | 0 | 100 | 177 |
| 8 | true | 1 | 100 | 285 |
| 8 | true | 0 | 100 | 279 |
| 8 | false | 1 | 100 | 288 |
| 8 | false | 0 | 100 | 279 |
| 4 | true | 1 | 100 | 489 |
| 4 | true | 0 | 100 | 483 |
| 4 | false | 1 | 100 | 489 |
| 4 | false | 0 | 100 | 483 |
| 2 | true | 1 | 100 | 891 |
| 2 | true | 0 | 100 | 891 |
| 2 | false | 1 | 100 | 897 |
| 2 | false | 0 | 100 | 891 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 1680 |
| 1 | false | 0 | 100 | 1680 |

### mlp

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 17222 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 26627 |
| 16 | true | 0 | 100 | 15310 |
| 16 | false | 1 | 100 | 30419 |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 30573 |
| 8 | true | 0 | 100 | 30565 |
| 8 | false | 1 | 100 | 30577 |
| 8 | false | 0 | 100 | 30565 |
| 4 | true | 1 | 100 | 61016 |
| 4 | true | 0 | 100 | 61008 |
| 4 | false | 1 | 100 | 61016 |
| 4 | false | 0 | 100 | 61008 |
| 2 | true | 1 | 100 | 121894 |
| 2 | true | 0 | 100 | 121894 |
| 2 | false | 1 | 100 | 151511 |
| 2 | false | 0 | 100 | 121894 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 244151 |
| 1 | false | 0 | 100 | 244151 |

### mnist

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 169985 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 299551 |
| 16 | true | 0 | 100 | 269006 |
| 16 | false | 1 | 100 | 331662 |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 551173 |
| 8 | true | 0 | 100 | 537130 |
| 8 | false | 1 | 100 | 570340 |
| 8 | false | 0 | 100 | 537134 |
| 4 | true | 1 | 100 | 1073385 |
| 4 | true | 0 | 100 | 1073302 |
| 4 | false | 1 | 100 | 1073613 |
| 4 | false | 0 | 100 | 1073306 |
| 2 | true | 1 | 100 | 2145593 |
| 2 | true | 0 | 100 | 2145590 |
| 2 | false | 1 | 100 | 2200564 |
| 2 | false | 0 | 100 | 2145594 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 4298589 |
| 1 | false | 0 | 100 | 4298589 |

### simple_mnist

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 19304 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | 19302 |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 16576 |
| 16 | true | 0 | 100 | 12425 |
| 16 | false | 1 | 100 | 17952 |
| 16 | false | 0 | 100 | 12423 |
| 8 | true | 1 | 100 | 17924 |
| 8 | true | 0 | 100 | 17892 |
| 8 | false | 1 | 100 | 17929 |
| 8 | false | 0 | 100 | 17892 |
| 4 | true | 1 | 100 | 28679 |
| 4 | true | 0 | 100 | 28619 |
| 4 | false | 1 | 100 | 28681 |
| 4 | false | 0 | 100 | 28621 |
| 2 | true | 1 | 100 | 51480 |
| 2 | true | 0 | 100 | 51479 |
| 2 | false | 1 | 100 | 58243 |
| 2 | false | 0 | 100 | 51480 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 102802 |
| 1 | false | 0 | 100 | 102802 |

### small_resnet

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | error |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 606559 |
| 16 | true | 0 | 100 | error |
| 16 | false | 1 | 100 | error |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 1180841 |
| 8 | true | 0 | 100 | 1180334 |
| 8 | false | 1 | 100 | 1190194 |
| 8 | false | 0 | 100 | 1180346 |
| 4 | true | 1 | 100 | 2355704 |
| 4 | true | 0 | 100 | 2354869 |
| 4 | false | 1 | 100 | 2355716 |
| 4 | false | 0 | 100 | 2354881 |
| 2 | true | 1 | 100 | 4704422 |
| 2 | true | 0 | 100 | 4704405 |
| 2 | false | 1 | 100 | 4712512 |
| 2 | false | 0 | 100 | 4704411 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 9398704 |
| 1 | false | 0 | 100 | 9398704 |
| 1 | false | 1 | 100 | 9430045 |
| 1 | false | 0 | 100 | 9430045 |
| 32 | 1 | 1 | 100 | error |
| 32 | 1 | 0 | 100 | error |
| 32 | 0 | 1 | 100 | error |
| 32 | 0 | 0 | 100 | error |
| 16 | 1 | 1 | 100 | 606572 |
| 16 | 1 | 0 | 100 | error |
| 16 | 0 | 1 | 100 | error |
| 16 | 0 | 0 | 100 | error |
| 8 | 1 | 1 | 100 | 1180844 |
| 8 | 1 | 0 | 100 | 1180343 |
| 8 | 0 | 1 | 100 | 1190197 |
| 8 | 0 | 0 | 100 | 1180355 |
| 4 | 1 | 1 | 100 | 2355707 |
| 4 | 1 | 0 | 100 | 2354878 |
| 4 | 0 | 1 | 100 | 2355719 |
| 4 | 0 | 0 | 100 | 2354890 |
| 2 | 1 | 1 | 100 | 4704425 |
| 2 | 1 | 0 | 100 | 4704414 |
| 2 | 0 | 1 | 100 | 4712515 |
| 2 | 0 | 0 | 100 | 4704420 |
| 1 | 1 | 1 | 0 | skipped |
| 1 | 1 | 0 | 0 | skipped |
| 1 | 0 | 1 | 100 | 9398713 |
| 1 | 0 | 0 | 100 | 9398713 |

### sms_cnn

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 109129 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 109334 |
| 16 | true | 0 | 100 | 107508 |
| 16 | false | 1 | 100 | 110275 |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 112554 |
| 8 | true | 0 | 100 | 110901 |
| 8 | false | 1 | 100 | 112581 |
| 8 | false | 0 | 100 | 110909 |
| 4 | true | 1 | 100 | 221430 |
| 4 | true | 0 | 100 | 220098 |
| 4 | false | 1 | 100 | 221434 |
| 4 | false | 0 | 100 | 220102 |
| 2 | true | 1 | 100 | 438818 |
| 2 | true | 0 | 100 | 438814 |
| 2 | false | 1 | 100 | 441629 |
| 2 | false | 0 | 100 | 438818 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 856347 |
| 1 | false | 0 | 100 | 856347 |
